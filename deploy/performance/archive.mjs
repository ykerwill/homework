// Run from the repository root after collect.ps1. Only explicitly selected runs are exported.
import { readFileSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { gzipSync } from 'node:zlib';

const out = process.env.PERF_RESULTS_DIR || 'target/performance-results';
mkdirSync(out, {recursive:true});
const runs = [], samples = [], seconds = [], endpoints = [], usage = [];
const slices = [], stages = [];
for (const id of process.argv.slice(2)) {
  if (!/^perf-[a-z0-9-]+$/.test(id)) throw Error(id);
  let name;
  for (const line of readFileSync('target/'+id+'.log','utf8').split(/\r?\n/)) {
    if (line.startsWith('START ')) name = line.split(' ')[1];
    if (line.startsWith('WINDOWS ')) {
      for (const [key,timing] of Object.entries(JSON.parse(line.slice(8)))) {
        const [index,endpoint] = key.split('/');
        slices.push({name,startSeconds:Number(index)*300,endpoint,...timing});
      }
    }
    if (line.startsWith('STAGE ')) {
      const [,stage,json] = line.match(/^STAGE (\d+) (.+)$/);
      const {seconds,users,posted,latency} = JSON.parse(json);
      stages.push({name,stage,seconds,users,posted,...latency});
    }
    if (line.startsWith('RESULT ')) runs.push(JSON.parse(line.slice(7)));
    if (line.startsWith('SAMPLE ')) samples.push(JSON.parse(line.slice(7)));
  }
  const path = 'target/'+id+'-usage.csv';
  if (existsSync(path)) for (const row of readFileSync(path,'utf8').trim().split(/\r?\n/)) {
    const [utc,pod,cpu,memory] = row.trim().split(',');
    usage.push({group:id,utc,pod,cpu,memory});
  }
}
if (!runs.length || new Set(runs.map(x=>x.name)).size !== runs.length) throw Error('Missing or duplicate runs');
function csv(file, rows) {
  if (!rows.length) return;
  const keys = Object.keys(rows[0]);
  const lines = rows.map(row=>keys.map(key=>row[key]??'').join(','));
  const content = [keys.join(','),...lines,''].join('\n');
  if (file === 'seconds') writeFileSync(out+'/seconds.csv.gz',gzipSync(content));
  else writeFileSync(out+'/'+file+'.csv',content);
}
const summary = runs.map(({name,measuredAt,run})=>{
  const {plan:p,stats:s,audit:a} = run;
  const errors = s.errors+s.timeouts+s.conflicts;
  const total = s.posted+s.reads+s.replays+s.rejectedReplays+s.rejected+errors;
  if (total !== s.requests || s.late+s.busy !== s.dropped ||
      (p.rate && run.phase==='complete' && s.requests+s.dropped!==p.rate*p.seconds)) throw Error(name);
  seconds.push(...s.points.map(point=>({name,...point})));
  delete s.points;
  for (const [endpoint,timing] of Object.entries(s.endpoints)) endpoints.push({name,endpoint,...timing});
  return {name,utc:measuredAt,phase:run.phase,users:p.users,rate:p.rate,elapsed:s.elapsed,
    planned:p.rate?p.rate*p.seconds:'',requests:s.requests,late:s.late,busy:s.busy,
    posted:s.posted,reads:s.reads,replays:s.replays,rejected:s.rejected+s.rejectedReplays,
    errors:s.errors,timeouts:s.timeouts,conflicts:s.conflicts,rps:s.rps,tps:s.tps,
    p50:s.p50,p95:s.p95,p99:s.p99,max:s.max,dispatchP99:s.dispatch.p99,scheduledP99:s.scheduled.p99,
    audit:a?.passed,dbPostings:a?.posted,difference:a?.difference,unresolved:a?.unresolved};
});
csv('summary',summary);
csv('seconds',seconds);
csv('endpoints',endpoints);
csv('resources',usage);
csv('slices',slices.sort((a,b)=>a.startSeconds-b.startSeconds));
csv('stages',stages);
const windows = [], runtime = [];
for (const {name,measuredAt,run} of runs) {
  const start = Date.parse(measuredAt);
  const series = samples.filter(x=>x.name===name && Date.parse(x.at)>=start
    && Date.parse(x.at)<=start+run.stats.elapsed*1000);
  if (series.length<2) continue;
  const a = series[0], b = series.at(-1);
  const elapsed = (Date.parse(b.at)-Date.parse(a.at))/1000;
  const delta = key=>b[key]-a[key];
  const pods = row=>Object.keys(row).filter(k=>k.startsWith('pod-'));
  function total(row,prefix) {
    return pods(row).reduce((sum,id)=>sum + Object.entries(row[id])
      .filter(([key])=>key.split('{')[0]===prefix)
      .reduce((n,[,value])=>n+value,0),0);
  }
  for (const row of samples.filter(x=>x.name===name && pods(x).length)) {
    const value = key=>total(row,key);
    runtime.push({name,second:((Date.parse(row.at)-start)/1000).toFixed(2),pods:pods(row).length,
      heapMiB:(value('jvm_memory_used_bytes')/1048576).toFixed(2),
      liveMiB:(value('jvm_gc_live_data_size_bytes')/1048576).toFixed(2),
      gcSeconds:value('jvm_gc_pause_seconds_sum'),active:value('hikaricp_connections_active'),
      pending:value('hikaricp_connections_pending'),timeouts:value('hikaricp_connections_timeout_total'),
      threads:value('jvm_threads_live_threads'),gcCount:value('jvm_gc_pause_seconds_count')});
  }
  const peak = key=>Math.max(...series.map(row=>total(row,key)));
  const inc = key=>total(b,key)-total(a,key);
  const meanMs = key=>{
    const n = inc(key+'_count');
    return n>0 ? 1000*inc(key+'_sum')/n : null;
  };
  const stable = series.every(row=>pods(row).sort().join()===pods(a).sort().join() && pods(row).length);
  windows.push({name,from:a.at,to:b.at,samples:series.length,stable,
    generatorCores:delta('usage_usec')/elapsed/1e6,throttledPeriods:delta('nr_throttled'),
    periods:delta('nr_periods'),activePeak:peak('hikaricp_connections_active'),
    waitingPeak:peak('hikaricp_connections_pending'),
    acquireMs:stable?meanMs('hikaricp_connections_acquire_seconds'):null,
    holdMs:stable?meanMs('hikaricp_connections_usage_seconds'):null,
    acquisitions:stable?inc('hikaricp_connections_acquire_seconds_count'):null,
    poolTimeouts:stable?inc('hikaricp_connections_timeout_total'):null,
    retries:stable?inc('bank_transfer_retries_total'):null,
    rowWaits:delta('Innodb_row_lock_waits'),rowWaitMs:delta('Innodb_row_lock_time'),
    logWaits:delta('Innodb_log_waits'),commits:delta('Com_commit')});
}
csv('windows',windows);
csv('runtime',runtime);
writeFileSync(out+'/runs.json',JSON.stringify(runs,null,2));
writeFileSync(out+'/metrics.ndjson.gz',gzipSync(samples.map(x=>JSON.stringify(x)).join('\n')+'\n'));
console.log(runs.length+' runs, '+samples.length+' metric samples, '+seconds.length+' intervals');
