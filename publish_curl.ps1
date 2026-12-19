# CurioTV 1.4.1 发布（curl 版，带 --ssl-no-revoke）
# 用法:  $env:GH_TOKEN="github_pat_xxx"; .\publish_curl.ps1 -Tag v1.4.1 -Dist "D:\deepseek\1\dist141"
# token 需要: Fine-grained PAT 对本仓库 Contents: Read and write（classic PAT 勾 repo）
param(
    [string]$Token = "",
    [string]$Owner = "chenqwe779",
    [string]$Repo = "CurioTV2",
    [string]$Tag = "v1.4.1",
    [string]$Dist = "D:\deepseek\1\dist141"
)
$ErrorActionPreference = "Stop"
if (-not $Token) { $Token = $env:GH_TOKEN }
if (-not $Token) { throw "没有 token" }

$Api = "https://api.github.com/repos/$Owner/$Repo"
$curl = "curl.exe"
$common = @("--ssl-no-revoke", "-s", "-H", "Authorization: token $Token",
            "-H", "User-Agent: CurioTV-publish", "-H", "Accept: application/vnd.github+json",
            "-H", "X-GitHub-Api-Version: 2022-11-28")

function GhJson([string]$Method, [string]$Url, [string]$DataFile = "") {
    $a = @()
    $a += $common
    if ($Method -ne "GET") { $a += @("-X", $Method) }
    if ($DataFile) { $a += @("-H", "Content-Type: application/json", "--data-binary", "@$DataFile") }
    $tmp = Join-Path $env:TEMP ("gh_" + [guid]::NewGuid().ToString("N") + ".json")
    $a += @("-o", $tmp, "-w", "%{http_code}", "--max-time", "120", $Url)
    $code = & $curl @a
    $raw = Get-Content $tmp -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    Remove-Item $tmp -ErrorAction SilentlyContinue
    return @{ code = [int]$code; raw = $raw; json = ($raw | ConvertFrom-Json) }
}

function WriteBody($obj) {
    $f = Join-Path $env:TEMP ("body_" + [guid]::NewGuid().ToString("N") + ".json")
    [IO.File]::WriteAllText($f, ($obj | ConvertTo-Json -Depth 6), (New-Object System.Text.UTF8Encoding($false)))
    return $f
}

# 1) 身份
$me = GhJson "GET" "https://api.github.com/user"
if ($me.code -ne 200) { throw "token 无效: HTTP $($me.code) $($me.raw)" }
Write-Host "token 属于: $($me.json.login)" -ForegroundColor Green

# 2) Release
$rel = GhJson "GET" "$Api/releases/tags/$Tag"
if ($rel.code -eq 404) {
    $f = WriteBody @{ tag_name = $Tag; name = "CurioTV $Tag"; body = "CurioTV $Tag"; draft = $false; prerelease = $false; target_commitish = "main" }
    $rel = GhJson "POST" "$Api/releases" $f
    Remove-Item $f -ErrorAction SilentlyContinue
    if ($rel.code -ne 201) { throw "建 Release 失败 HTTP $($rel.code): $($rel.raw)" }
    Write-Host "已建 Release $Tag (id $($rel.json.id))" -ForegroundColor Green
} else {
    $rel = $rel
    Write-Host "Release $Tag 已存在 (id $($rel.json.id))" -ForegroundColor Yellow
}

# 3) 上传四个 APK
$apks = @("CurioTV-arm32.apk", "CurioTV-arm64.apk", "CurioTV-x86_64.apk", "CurioTV-universal.apk")
$assets = GhJson "GET" "$Api/releases/$($rel.json.id)/assets"
foreach ($a in $apks) {
    $old = $assets.json | Where-Object { $_.name -eq $a }
    if ($old) {
        GhJson "DELETE" "$Api/releases/assets/$($old.id)" | Out-Null
        Write-Host "  删旧附件 $a"
    }
}
foreach ($a in $apks) {
    $path = Join-Path $Dist $a
    if (-not (Test-Path $path)) { Write-Host "  缺少 $a" -ForegroundColor Red; continue }
    $tmp = Join-Path $env:TEMP ("up_" + $a + ".json")
    $code = & $curl @common -H "Content-Type: application/vnd.android.package-archive" -X POST --data-binary "@$path" -o $tmp -w "%{http_code}" --max-time 600 "https://uploads.github.com/repos/$Owner/$Repo/releases/$($rel.json.id)/assets?name=$a"
    $raw = Get-Content $tmp -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    $j = $raw | ConvertFrom-Json
    if ([int]$code -eq 201) { Write-Host ("  上传 {0,-24} {1:N0} B state={2}" -f $a, (Get-Item $path).Length, $j.state) -ForegroundColor Green }
    else { Write-Host "  上传 $a 失败 HTTP $code: $raw" -ForegroundColor Red }
}

# 4) 提交 update.json
$manifest = Join-Path $Dist "update.json"
$text = [IO.File]::ReadAllText($manifest, [Text.Encoding]::UTF8)
$cur = GhJson "GET" "$Api/contents/update.json?ref=main"
$body = @{
    message = "update.json -> $Tag"
    content = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($text))
    branch  = "main"
}
if ($cur.code -eq 200) { $body.sha = $cur.json.sha }
$f = WriteBody $body
$r = GhJson "PUT" "$Api/contents/update.json" $f
Remove-Item $f -ErrorAction SilentlyContinue
if ($r.code -eq 200 -or $r.code -eq 201) { Write-Host "update.json 已提交到 main" -ForegroundColor Green }
else { throw "提交 update.json 失败 HTTP $($r.code): $($r.raw)" }
