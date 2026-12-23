# Run with PowerShell 7. Markdown and editable SVG files are the sources.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$records = Get-ChildItem "$root/docs/adr/0*.md" | Sort-Object Name
$pages = @((Get-Item "$root/ARCHITECTURE.md")) + $records
foreach ($page in $pages) {
    $main = $page.BaseName -eq 'ARCHITECTURE'
    $prefix = if ($main) { 'docs/adr/' } else { '' }
    $html = (ConvertFrom-Markdown -LiteralPath $page.FullName).Html
    $title = [regex]::Match($html, '<h1[^>]*>([^<]+)</h1>').Groups[1].Value
    $html = [regex]::Replace($html, 'href="([^"]+)\.md"', {
        param($match)
        $name = $match.Groups[1].Value
        if (Test-Path -LiteralPath "$($page.DirectoryName)/$name.html" -PathType Leaf -ErrorAction SilentlyContinue) {
            return 'href="' + $name + '.html"'
        }
        if ([IO.Path]::GetFileName($name) -in $pages.BaseName) { return 'href="' + $name + '.html"' }
        return $match.Value
    })
    $html = [regex]::Replace($html, 'src="docs/architecture/([a-z-]+\.svg)"', {
        param($match)
        $bytes = [IO.File]::ReadAllBytes("$PSScriptRoot/$($match.Groups[1].Value)")
        return 'src="data:image/svg+xml;base64,' + [Convert]::ToBase64String($bytes) + '"'
    })
    $html = $html.Replace('<table>','<div class="scroll"><table>').Replace('</table>','</table></div>')
    $toc = [regex]::Matches($html, '<h2 id="([^"]+)">([^<]+)</h2>') | ForEach-Object {
        '<a href="#' + $_.Groups[1].Value + '">' + $_.Groups[2].Value + '</a>'
    }
    $sectionNav = if ($main -and $toc) { '<strong>ON THIS PAGE</strong>' + ($toc -join '') }
    $decisions = foreach ($record in $records) {
        $name = (Get-Content $record.FullName -First 1) -replace '^# ADR-00(\d+) · ', '$1  '
        $current = if ($record.FullName -eq $page.FullName) { ' aria-current="page"' } else { '' }
        '<a' + $current + ' href="' + $prefix + $record.BaseName + '.html">' + $name + '</a>'
    }
    $overviewUrl = if ($main) { '#top' } else { '../../ARCHITECTURE.html' }
    @"
<!doctype html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title | ABC Bank</title>
<style>
*{box-sizing:border-box}
body{margin:0;background:#f4f7fa;color:#203449;font:16px/1.65 system-ui,sans-serif}
header{background:#102e4c;padding:17px 5vw;letter-spacing:.13em;font-size:13px;font-weight:650}
header a{color:white;text-decoration:none}
main{display:grid;grid-template-columns:255px minmax(0,1fr);gap:30px;max-width:1370px;margin:32px auto;padding:0 24px}
nav{align-self:start;position:sticky;top:15px;max-height:94vh;overflow:auto;padding:5px 0 18px;font-size:14px;line-height:1.4}
nav strong{display:block;margin:14px 0 10px 12px;letter-spacing:.13em;color:#076b68;font-size:12px}
nav a{display:block;border-left:2px solid #ccd9e3;padding:6px 10px;text-decoration:none;color:#2b4e6d}
nav a:hover,nav [aria-current]{background:#e0eef6;border-color:#16756d;color:#123450}
article{min-width:0;background:white;border:1px solid #dbe4ed;padding:clamp(20px,3.6vw,54px)}
h1,h2,h3{color:#123450;line-height:1.2;text-wrap:balance}
h1{font-size:clamp(28px,3.2vw,42px);letter-spacing:-.035em;margin:0}
h1+p{font-size:14px;color:#076b68;margin-bottom:28px}
h2{font-size:26px;margin:44px 0 14px;border-top:1px solid #d7e0ea;padding-top:24px;scroll-margin-top:10px}
.decision h2{margin:22px 0 6px;font-size:19px;border:0;padding:0}.decision h2+p{margin-top:0}h3{margin:28px 0 12px;font-size:20px}
a{color:#10599c;text-underline-offset:3px}
article a,code{overflow-wrap:anywhere}
code{font: .9em Consolas,monospace;background:#f1f5f8;padding:1px 3px}
img{display:block;width:100%;height:auto;margin:26px 0}
.scroll{overflow:auto}table{width:100%;border-collapse:collapse;font-size:14px;line-height:1.5;font-variant-numeric:tabular-nums}
th,td{padding:10px 12px;text-align:left;border-bottom:1px solid #dde5ed;vertical-align:top}
th{color:white;background:#193f60}tr:nth-child(even){background:#f5f8fb}li{margin-bottom:9px}
@media(max-width:900px){main{display:block;margin:0;padding:0}nav{display:flex;white-space:nowrap;position:static;padding:12px 6px}nav strong{display:none}article{border:0}}
@media(max-width:520px){header{font-size:10px;letter-spacing:.08em;padding:14px 16px}}
@media print{header,nav{display:none}body{background:white;font-size:10pt}main{display:block;margin:0;padding:0}article{border:0;padding:0}h1,h2,h3{break-after:avoid}img,tr{break-inside:avoid}img{max-height:68vh;object-fit:contain}table{font-size:9pt}.scroll{overflow:visible}td,th{padding:6px}th{background:#edf2f6;color:#123450}}
</style></head>
<body id="top"><header><a href="$overviewUrl">ABC BANK &nbsp; / &nbsp; ENGINEERING &nbsp; / &nbsp; ARCHITECTURE</a></header>
<main><nav aria-label="Contents">$sectionNav
<strong>DECISION RECORDS</strong>$($decisions -join '')</nav>
<article class="$(if ($main) { 'overview' } else { 'decision' })">$html</article></main></body></html>
"@ | Set-Content -LiteralPath ([IO.Path]::ChangeExtension($page.FullName, 'html')) -Encoding utf8NoBOM
}
