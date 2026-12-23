'use strict';
const $ = id => document.getElementById(id);
const form = $('controls');
const input = name => form.elements.namedItem(name);
const phases = {idle:'就绪',preparing:'准备账户',warmup:'预热中',running:'测试中',checking:'对账中',complete:'已完成',stopped:'已停止',failed:'测试异常'};
const fmt = (n, digits = 0) => n == null ? '—' : Number(n).toLocaleString('en-US', {maximumFractionDigits:digits});
const clock = value => [Math.floor(value/60), Math.floor(value%60)].map(n=>String(n).padStart(2,'0')).join(':');
const money = value => value == null ? '—' : value.replace(/\B(?=(\d{3})+\.)/g,',');
let last, loggedIn = false, polling = false, stopping = false;

function waves() {
  let paths = '';
  for (let i=0;i<25;i++) {
    const path = 'M-20 '+(62+i*5)+' C145 '+(218-i*4)+' 190 '+(-128+i*11)+' 330 '+(60+i*4)+' S495 '+(130-i*6)+' 535 '+(22+i*3);
    paths += '<path d="'+path+'" stroke="hsl('+(169+i*2)+',86%,73%)" stroke-opacity="'+(.78-i*.023)+'" stroke-width=".9"/>';
  }
  $('waves').innerHTML = paths;
}
function showLogin(show) {
  loggedIn = !show;
  $('app').hidden = show;
  $('login').hidden = !show;
  if (show) $('signIn').elements.password.focus();
}
async function api(path, data) {
  const res = await fetch('/api/'+path, data === undefined ? {} : {
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)
  });
  if (res.status === 401) showLogin(true);
  const body = await res.json();
  if (!res.ok) throw new Error(body.error || '操作失败');
  return body;
}
$('signIn').onsubmit = async event => {
  event.preventDefault();
  $('loginError').textContent = '';
  try {
    await api('login', Object.fromEntries(new FormData(event.currentTarget)));
    $('signIn').elements.password.value = '';
    await refresh();
  } catch (error) { $('loginError').textContent = error.message; }
};
$('logout').onclick = async () => {
  await api('logout', {});
  showLogin(true);
};
function toggle(id, show) {
  $(id).hidden = !show;
  $(id).querySelector('input').disabled = !show;
}
function configure() {
  const fixed = input('mode').value === 'rate';
  const scene = input('scenario').value;
  const write = ['transfer','debit','mixed'].includes(scene);
  $('userLabel').textContent = fixed ? '最大在途请求' : '并发用户';
  toggle('sleepField',!fixed);
  toggle('rateField',fixed);
  toggle('rampField',!fixed);
  toggle('hotField',write && scene !== 'debit');
  toggle('repeatField',write);
  toggle('amountField',write || scene === 'receipt');
  if (!last?.stats) $('duration').textContent = clock(Number(input('seconds').value));
}
form.onchange = configure;
form.onreset = () => setTimeout(configure);
form.addEventListener('invalid',event=>{
  const details = event.target.closest('details');
  if (details) details.open = true;
},true);

function settings() {
  const p = Object.fromEntries(new FormData(form));
  for (const key of ['users','seconds','warmup','ramp','rate','sleepMs','accounts','hot','repeats','seed']) {
    p[key] = Number(p[key] || 0);
  }
  p.amount ||= '1.00';
  if (p.scenario === 'receipt' && Number(p.opening) < Number(p.amount)) {
    throw new Error('回执查询需要先完成一笔转账，请提高单户期初余额。');
  }
  return p;
}
function notice(text) {
  $('notice').hidden = !text;
  $('notice').textContent = text;
}
form.onsubmit = async event => {
  event.preventDefault();
  $('start').disabled = true;
  notice('');
  try {
    await api('start',settings());
    stopping = false;
    await refresh();
  } catch (error) { notice(error.message); }
  finally { $('start').disabled = false; }
};
$('stop').onclick = async () => {
  try {
    await api('stop',{});
    stopping = true;
    $('stop').disabled = true;
    $('stop').textContent = '正在等待在途请求完成…';
  } catch (error) { notice(error.message); }
};

function chart(points, seconds, width) {
  const w = Math.max(275, Math.round(width)), h = 200, left = 42, right = w-18, bottom = 173;
  const max = Math.max(1,...points.map(p=>p.rps));
  const step = Math.pow(10,Math.floor(Math.log10(max/4)));
  const top = points.length ? Math.ceil(max/4/step)*step*4 : 100;
  const span = Math.max(1,seconds,points.at(-1)?.second || 0);
  const x = sec=>left+sec/span*(right-left), y = n=>bottom-n/top*152;
  let svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 '+w+' '+h+'" preserveAspectRatio="none" role="img" aria-label="每秒完成请求及首次入账趋势"><defs><linearGradient id="area" x1="0" x2="0" y1="0" y2="1"><stop offset="0%" stop-color="#427cff" stop-opacity=".17"/><stop offset="100%" stop-color="#427cff" stop-opacity=".01"/></linearGradient></defs>';
  for(let i=0;i<=4;i++) {
    const n = top*i/4;
    svg += '<path d="M'+left+' '+y(n)+'H'+right+'" stroke="#e5ebf3" stroke-dasharray="4 4"/><text fill="#8997ab" x="0" y="'+(y(n)+4)+'" font-size="11">'+fmt(n,1)+'</text>';
  }
  const ticks = w < 450 ? 4 : 6;
  for (let i=0;i<=ticks;i++) {
    const seconds = span*i/ticks;
    svg += '<text fill="#8997ab" text-anchor="middle" font-size="11" x="'+x(seconds)+'" y="194">'+fmt(seconds,1)+'s</text>';
  }
  if (!points.length) svg += '<text x="'+((left+right)/2)+'" y="92" font-size="13" text-anchor="middle" fill="#8191a9">启动测试后显示实时曲线</text>';
  else {
    for(const [key,color] of [['rps','#235ce6'],['tps','#009c83']]) {
      const path = 'M'+left+' '+bottom+points.map(p=>' L'+x(p.second)+' '+y(p[key])).join('');
      const end = points.at(-1);
      if(key==='rps') svg += '<path d="'+path+' V'+bottom+' Z" fill="url(#area)"/>';
      svg += '<path d="'+path+'" stroke="'+color+'" fill="none" stroke-width="2.2"/><circle cx="'+x(end.second)+'" cy="'+y(end[key])+'" r="3" fill="'+color+'"/>';
    }
  }
  return svg+'</svg>';
}

function pill(id, text, type) {
  $(id).className = 'pill '+type;
  $(id).textContent = text;
}
function items(rows) {
  return rows.map(([name,value,warn]) => '<div class="item '+(warn?'warn':'')+'">'+name+'<strong>'+value+'</strong></div>').join('');
}
function render(data) {
  const {phase,done,plan,stats:s,audit:a} = data;
  const seconds = plan?.seconds ?? Number(input('seconds').value);
  const hasResults = s?.requests > 0;
  const ratio = hasResults ? 100 * (s.posted + s.reads + s.replays) / s.requests : null;
  $('metrics').innerHTML = [
    ['请求吞吐',fmt(hasResults ? s.rps : null,1),'RPS'],['首次入账',fmt(hasResults ? s.tps : null,1),'TPS'],
    ['P99 延迟',fmt(hasResults ? s.p99 : null,2),'ms'],['请求成功率',fmt(ratio,2),'%']
  ].map(([name,value,unit])=>'<div class="metric"><div>'+name+'</div><strong>'+value+'</strong><small>'+unit+'</small></div>').join('');
  $('plot').innerHTML = chart(s?.points || [],seconds,$('plot').clientWidth);
  $('elapsed').textContent = clock(s?.elapsed || 0);
  $('duration').textContent = clock(seconds);
  $('progress').max = seconds;
  $('progress').value = s?.elapsed || 0;
  const latency = key => fmt(hasResults ? s[key] : null, 2);
  $('percentiles').textContent = `平均 ${latency('average')}  /  P50 ${latency('p50')}  /  P95 ${latency('p95')} ms`;
  $('counts').innerHTML = items([['总请求',fmt(s?.requests)],['首次入账',fmt(s?.posted)],['查询成功',fmt(s?.reads)],
    ['成功重放',fmt(s?.replays)],['业务拒绝',fmt(s ? s.rejected + s.rejectedReplays : null),s?.rejected],
    ['错误 / 超时',fmt(s ? s.errors+s.conflicts:null)+' / '+fmt(s?.timeouts),s?.errors||s?.conflicts||s?.timeouts],
    ['调度迟到',fmt(s?.late),s?.late],['并发已满',fmt(s?.busy),s?.busy],
    ...Object.entries(s?.endpoints || {}).map(([name,t]) =>
      [name+' P95 / P99 (ms)',fmt(t.p95,2)+' / '+fmt(t.p99,2)])]);
  $('ledger').innerHTML = items([['期初总额 (元)',money(a?.opening)],['期末总额 (元)',money(a?.closing)],
    ['资金差额 (元)',money(a?.difference),Number(a?.difference)],['异常账户',fmt(a?.mismatches),a?.mismatches],
    ['待确认',fmt(a?.unresolved),a?.unresolved]]);
  $('auditDetail').hidden = !a;
  if (a) {
    $('auditDetail').textContent = `数据库入账 ${fmt(a.posted)} 笔 · 拒绝 ${fmt(a.rejected)} 笔 · 明细异常 ${fmt(a.invalidDetails)} 笔 · 负余额 ${fmt(a.negatives)} 户`;
  }
  const pass = a?.passed && !s.conflicts;
  pill('auditResult',a ? pass?'核对通过':'存在差异' : phase==='failed'?'未完成':'待核对',a ? pass?'good':'bad':'');
  pill('phase', phases[phase], !done?'busy':phase==='failed'?'bad':phase==='complete'?'good':'');
  $('batch').textContent = data.batch ? '批次  '+data.batch : 'JDK 21 · Virtual Threads';
  $('start').hidden = !done;
  $('stop').hidden = done;
  $('reset').disabled = $('fields').disabled = !done;
  $('export').disabled = !done || !s;
  if (done) stopping = false;
  if (!stopping) {
    $('stop').disabled = phase==='checking';
    $('stop').textContent = phase==='checking'?'正在核对账务…':'■  停止测试';
  }
  if (data.message || last?.phase !== phase || !done) notice(data.message);
}

async function refresh() {
  if (polling) return;
  polling = true;
  try {
    const data = await api('state');
    if (!loggedIn) showLogin(false);
    if (data.plan && (!last || data.batch !== last.batch)) {
      input('mode').value = data.plan.rate ? 'rate' : 'users';
      for (const [key,value] of Object.entries(data.plan)) {
        if (!input(key) || (key === 'rate' && !value)) continue;
        input(key).value = ['amount', 'opening'].includes(key) ? Number(value).toFixed(2) : value;
      }
      configure();
    }
    render(data);
    last = data;
  } catch (error) {
    if (loggedIn) notice('控制台连接中断，正在重试。');
    else showLogin(true);
  } finally { polling = false; }
}
window.addEventListener('resize',()=>{if(last && loggedIn) render(last);});
$('export').onclick = () => {
  if (!last?.done || !last.stats) return;
  const {plan,stats,audit,batch} = last;
  const {points,endpoints,scheduled,dispatch,...values} = stats;
  for (const [key,timing] of Object.entries({...endpoints,scheduled,dispatch})) {
    if (timing?.requests) values[key+' P50 / P95 / P99 (ms)'] =
      [timing.p50,timing.p95,timing.p99].map(v=>fmt(v,2)).join(' / ');
  }
  const rows = object=>Object.entries(object || {}).filter(([,v])=>v!=null).map(([k,v])=>'<tr><td>'+k+'</td><td>'+v+'</td></tr>').join('');
  const html = '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>压测报告 · '+batch+'</title><style>body{font:15px/1.6 system-ui;color:#182946;max-width:900px;margin:45px auto;padding:0 20px}table{border-collapse:collapse;width:100%}td,th{padding:7px 15px;text-align:left;border-bottom:1px solid #dce4ee}td:first-child{width:44%}h2{font-size:19px;margin-top:30px}svg{display:block;width:100%;stroke:none;fill:none}</style>'
    +'<h1>ABC Bank · 交易性能报告</h1><p>'+batch+' · '+phases[last.phase]+' · core_banking_test · JDK 21</p>'
    +'<p>请求 '+stats.requests+' 次 · 首次成功回执 '+fmt(stats.tps,2)+' TPS · P99 '+fmt(stats.p99,2)+' ms · '+$('auditResult').textContent+'</p>'
    +'<h2>吞吐量趋势 · 蓝色 RPS / 绿色 TPS</h2>'+chart(stats.points,plan.seconds,850)
    +'<h2>负载配置</h2><table>'+rows(plan)+'</table><h2>请求统计</h2><table>'+rows(values)+'</table>'
    +'<h2>账务核对</h2><table>'+rows(audit)+'</table><p>耗时以秒计，延迟以毫秒计，金额单位为人民币元。请求统计包含重放。入账 TPS 按首次确认成功的交易计算，最终入账数以对账为准。预热与初始化不计入吞吐量。</p></html>';
  const url = URL.createObjectURL(new Blob([html],{type:'text/html;charset=utf-8'}));
  const link = document.createElement('a');
  link.href = url;
  link.download = batch+'report.html';
  link.click();
  setTimeout(()=>URL.revokeObjectURL(url),5000);
};
waves();
configure();
refresh();
setInterval(()=>{if(loggedIn) refresh();},1000);
