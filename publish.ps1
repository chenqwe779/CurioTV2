# CurioTV 一键发布：把 dist10 里的四个 apk 传成 Release 附件，并把 update.json 推到仓库根目录
#
# 用法（二选一）：
#   .\publish.ps1                                   # 交互式粘贴 token
#   .\publish.ps1 -Token ghp_xxxxxxxx               # 直接给
#   $env:GH_TOKEN="ghp_xxx"; .\publish.ps1          # 读环境变量
#
# token 需要什么权限：Classic token 勾 repo 就行；Fine-grained token 给
#   Contents: Read and write（传 update.json 用）
#   Administration 不用
# Release 附件上传走的是 Contents 权限，同一个 token 就够。
#
# 代理：本机 127.0.0.1:7897（Clash）。直连 github.com 会 20 秒超时，脚本默认走代理，
#       端口不对就改下面 $Proxy。

param(
    [string]$Token = "",
    [string]$Owner = "chenqwe779",
    [string]$Repo = "CurioTV2",
    [string]$Tag = "v1.1",
    [string]$Dist = "D:\deepseek\1\tvbrowser\dist14",
    [string]$Proxy = "http://127.0.0.1:7897"
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

if (-not $Token) { $Token = $env:GH_TOKEN }
if (-not $Token) {
    Write-Host "需要一个 GitHub token（Settings -> Developer settings -> Personal access tokens）" -ForegroundColor Yellow
    $sec = Read-Host "粘贴 token" -AsSecureString
    $Token = [Runtime.InteropServices.Marshal]::PtrToStringAuto(
        [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
}
if (-not $Token) { throw "没给 token，退出。" }

$ApiBase = "https://api.github.com/repos/$Owner/$Repo"
$Headers = @{
    Authorization          = "token $Token"
    Accept                 = "application/vnd.github+json"
    "User-Agent"           = "CurioTV-publish"
    "X-GitHub-Api-Version" = "2022-11-28"
}

function Invoke-GH {
    param([string]$Method, [string]$Url, $Body, [string]$ContentType = "application/json")
    $p = @{
        Method      = $Method
        Uri         = $Url
        Headers     = $Headers
        TimeoutSec  = 120
        UseBasicParsing = $true
    }
    if ($Proxy) { $p.Proxy = $Proxy }
    if ($Body -ne $null) { $p.Body = $Body; $p.ContentType = $ContentType }
    try {
        return Invoke-WebRequest @p
    } catch {
        $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { "ERR" }
        $msg  = if ($_.ErrorDetails) { $_.ErrorDetails.Message } else { $_.Exception.Message }
        if ("$msg" -match "rate limit exceeded") {
            $msg = "api.github.com 对该出口 IP 的匿名配额（60 次/小时）用完了。带上 token 就是 5000 次/小时，重新跑一次一般就过。"
        }
        throw "HTTP $code  $Method $Url`n$msg"
    }
}

# 1) 先认一下 token 是谁的，顺便确认仓库读写权限
try {
    $me = (Invoke-GH "GET" "https://api.github.com/user").Content | ConvertFrom-Json
    Write-Host "token 属于：$($me.login)" -ForegroundColor Green
} catch {
    throw "token 无效或 api.github.com 连不上：`n$_"
}

try {
    $repoInfo = (Invoke-GH "GET" $ApiBase).Content | ConvertFrom-Json
} catch {
    if ("$_" -match "404") {
        $repoInfo = $null
        Write-Host "仓库 $Owner/$Repo 不存在，准备新建…" -ForegroundColor Yellow
    } else { throw }
}

# 2) 仓库不存在就建（公开，私有仓库的 raw 直链需要 token，App 里没做）
if (-not $repoInfo) {
    $body = @{ name = $Repo; private = $false; description = "CurioTV - TV browser"; has_issues = $false } | ConvertTo-Json
    $repoInfo = (Invoke-GH "POST" "https://api.github.com/user/repos" $body).Content | ConvertFrom-Json
    Write-Host "已新建公开仓库 $($repoInfo.full_name)" -ForegroundColor Green
}
$branch = $repoInfo.default_branch
if (-not $branch) { $branch = "main" }
Write-Host "仓库 $($repoInfo.full_name)  public=$(-not $repoInfo.private)  branch=$branch"

# 3) 建 Release（已存在就复用）
$release = $null
try {
    $release = (Invoke-GH "GET" "$ApiBase/releases/tags/$Tag").Content | ConvertFrom-Json
    Write-Host "Release $Tag 已存在，往上面补附件" -ForegroundColor Yellow
} catch {
    $body = @{
        tag_name         = $Tag
        name           = "CurioTV $Tag"
        body           = "CurioTV $Tag"
        draft          = $false
        prerelease     = $false
        target_commitish = $branch
    } | ConvertTo-Json
    $release = (Invoke-GH "POST" "$ApiBase/releases" $body).Content | ConvertFrom-Json
    Write-Host "已建 Release $Tag" -ForegroundColor Green
}

# 4) 传四个 apk。重名先删，避免 upload 返回 422 already_exists
$apks = @("CurioTV-arm32.apk", "CurioTV-arm64.apk", "CurioTV-x86_64.apk", "CurioTV-universal.apk")
$assets = (Invoke-GH "GET" "$ApiBase/releases/$($release.id)/assets").Content | ConvertFrom-Json
foreach ($a in $apks) {
    $old = $assets | Where-Object { $_.name -eq $a }
    if ($old) {
        Invoke-GH "DELETE" "$ApiBase/releases/assets/$($old.id)" | Out-Null
        Write-Host "  删旧附件 $a"
    }
}

foreach ($a in $apks) {
    $path = Join-Path $Dist $a
    if (-not (Test-Path $path)) { Write-Host "  跳过（dist 里没有）$a" -ForegroundColor Yellow; continue }
    $size = (Get-Item $path).Length
    $uploadUrl = "https://uploads.github.com/repos/$Owner/$Repo/releases/$($release.id)/assets?name=$a"
    $p = @{
        Method      = "POST"
        Uri         = $uploadUrl
        Headers     = $Headers
        InFile      = $path
        ContentType = "application/vnd.android.package-archive"
        TimeoutSec  = 600
        UseBasicParsing = $true
    }
    if ($Proxy) { $p.Proxy = $Proxy }
    try {
        $r = Invoke-WebRequest @p
        $j = $r.Content | ConvertFrom-Json
        Write-Host ("  上传 {0,-24} {1,10:N0} B  state={2}" -f $a, $size, $j.state) -ForegroundColor Green
    } catch {
        $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { "ERR" }
        Write-Host ("  上传 {0} 失败 HTTP {1}: {2}" -f $a, $code, $_.ErrorDetails.Message) -ForegroundColor Red
    }
}

# 5) 把 update.json 推到仓库根目录（已存在就带 sha 更新）
$manifestLocal = Join-Path $Dist "update.json"
$manifestText = [System.IO.File]::ReadAllText($manifestLocal, [System.Text.Encoding]::UTF8)

$sha = $null
try {
    $cur = (Invoke-GH "GET" "$ApiBase/contents/update.json?ref=$branch").Content | ConvertFrom-Json
    $sha = $cur.sha
} catch { }

$body = @{
    message = "update.json -> $Tag"
    content = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($manifestText))
    branch  = $branch
}
if ($sha) { $body.sha = $sha }
$json = $body | ConvertTo-Json
$r = Invoke-GH "PUT" "$ApiBase/contents/update.json" $json
Write-Host "update.json 已提交到 $branch" -ForegroundColor Green

Write-Host ""
Write-Host "清单地址（App 默认值）：" -ForegroundColor Cyan
Write-Host "  https://raw.githubusercontent.com/$Owner/$Repo/$branch/update.json"
Write-Host "镜像（国内备用）："
Write-Host "  https://cdn.jsdelivr.net/gh/$Owner/$Repo@$branch/update.json"
Write-Host "下载地址示例："
Write-Host "  https://github.com/$Owner/$Repo/releases/download/$Tag/CurioTV-arm32.apk"
