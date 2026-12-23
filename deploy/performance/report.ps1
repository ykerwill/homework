# Generate the readable report from the reviewed Markdown and local vector charts.
param([ValidateSet('performance-test-report','functional-and-coverage','resilience-test-report')][string]$Report = 'performance-test-report')
$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../../docs/performance'
$body = (ConvertFrom-Markdown -Path "$root/$Report.md").Html
$body = $body.Replace('functional-and-coverage.md#concurrent-debit-test','functional-and-coverage.html#concurrent-debit-test')
$body = $body -replace 'href="([a-z-]+)\.md([#"])', 'href="$1.html$2'
$title = [regex]::Match($body, '<h1[^>]*>([^<]+)</h1>').Groups[1].Value
foreach ($chart in (Get-ChildItem -LiteralPath "$root/charts" -Filter '*.svg')) {
    $bytes = [IO.File]::ReadAllBytes($chart.FullName)
    $body = $body.Replace("charts/$($chart.Name)", "data:image/svg+xml;base64,$([Convert]::ToBase64String($bytes))")
}
$links = [regex]::Matches($body, '<h2 id="([^"]+)">([^<]+)</h2>') | ForEach-Object {
    '<a href="#' + $_.Groups[1].Value + '">' + $_.Groups[2].Value + '</a>'
}
$body = $body.Replace('<table>', '<div class="data"><table>').Replace('</table>', '</table></div>')
@"
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title>
<style>
*{box-sizing:border-box}body{margin:0;color:#203449;background:#f6f8fb;font:16px/1.65 system-ui,sans-serif}
header{background:#102e4c;color:white;font-weight:650;font-size:13px;padding:18px 5vw;letter-spacing:.14em}
main{max-width:1260px;margin:32px auto;display:grid;grid-template-columns:236px minmax(0,1fr);gap:20px;padding:0 18px}
nav{align-self:start;position:sticky;top:18px;display:grid;gap:6px;font-size:13px;max-height:92vh;overflow:auto}
a{color:#10599c;text-underline-offset:3px}nav a{text-decoration:none;padding:5px 10px;border-left:2px solid #cad6e4}
nav a:hover{background:#e4edf7;border-color:#126397}article{min-width:0;background:#fff;padding:clamp(16px,4vw,52px);border:1px solid #dee6ef}
h1,h2,h3{line-height:1.22;color:#12324e;text-wrap:balance}h1{margin:0 0 12px;font-size:clamp(27px,3vw,41px);letter-spacing:-.035em}
h1+p{font-size:14px;color:#08736c}h2{margin:46px 0 16px;padding-top:24px;border-top:1px solid #dae2ec;font-size:24px;scroll-margin-top:12px}
img{display:block;max-width:100%;height:auto;margin:26px auto}code{overflow-wrap:anywhere;font-size:.86em}
.data{overflow:auto}table{border-collapse:collapse;width:100%;font-size:14px;line-height:1.4;font-variant-numeric:tabular-nums}
td,th{padding:10px 9px;text-align:left;border-bottom:1px solid #dde5ed}th{background:#193f60;color:white}tr:nth-child(even){background:#f3f7fa}
li{margin-bottom:9px}strong{font-weight:650}
@media(max-width:850px){main{display:block;margin:0;padding:0}nav{position:static;padding:12px;display:flex;overflow:auto;white-space:nowrap}}
@media print{body{background:white;font-size:10pt}header,nav{display:none}main{display:block;margin:0;padding:0}article{padding:0;border:none}
h2,h3{break-after:avoid}table,img,tr{break-inside:avoid}table{font-size:8.5pt}td,th{padding:5px}th{background:white;color:#102e4c}.data{overflow:visible}}
nav a:nth-child(3){margin-bottom:8px}nav a:nth-child(-n+3){font-weight:650}nav a[href="$Report.html"]{background:#e3f0f0;color:#065f59;border-color:#065f59}summary{cursor:pointer;color:#10599c;font-weight:650;padding:16px 0;border-top:1px solid #dbe4ed}details{margin-top:24px}@media print{details::details-content{display:block}summary{display:none}}
</style>
</head>
<body>
<header>ABC BANK &nbsp; / &nbsp; ENGINEERING &nbsp; / &nbsp; TEST REPORTS</header>
<main><nav aria-label="Contents">
<a href="functional-and-coverage.html">Functional tests</a>
<a href="performance-test-report.html">Performance tests</a>
<a href="resilience-test-report.html">Resilience tests</a>
$($links -join '')</nav>
<article>$body</article></main>
</body></html>
"@ | Set-Content "$root/$Report.html" -Encoding utf8NoBOM
