# 一键发布新版本到 VPS（升级分发）
#
# 用法：
#   .\deploy.ps1 -Apk "C:\path\to\app-debug.apk" -VersionCode 21 -VersionName "0.5.1" [-Notes "改动说明"]
#
# 前提：
#   - 本机可 SSH 到 VPS（默认 16.179.188.205，用户 zuoendeng，密钥可改）
#   - VPS 上 7001 端口已放通，并且运行着 python3 -m http.server 7001（部署在 ~/duelspot/update）
param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [Parameter(Mandatory = $true)][int]$VersionCode,
    [Parameter(Mandatory = $true)][string]$VersionName,
    [string]$Notes = "",
    [string]$Vps = "zuoendeng@16.179.188.205",
    [string]$Key = "C:\Users\zedeng\Desktop\SSH隧道工具\SSHkey.pem",
    [string]$BaseUrl = "http://16.179.188.205:7001"
)

$ErrorActionPreference = "Stop"
if (-not (Test-Path $Apk)) { throw "找不到 APK：$Apk" }

$hash = (Get-FileHash -Algorithm SHA256 $Apk).Hash.ToLower()
$file = "DuelSpotStepper-v$VersionName.apk"
$remote = "/home/zuoendeng/duelspot/update/$file"

Write-Host "上传 $Apk ($([math]::Round((Get-Item $Apk).Length/1MB,2)) MB) -> ${Vps}:$remote"
scp -i $Key -o StrictHostKeyChecking=no $Apk "$($Vps):$remote"
if ($LASTEXITCODE -ne 0) { throw "scp 失败" }

$json = @{
    versionCode = $VersionCode
    versionName = $VersionName
    url         = "$BaseUrl/$file"
    sha256      = $hash
    notes       = $Notes
} | ConvertTo-Json -Compress

$remoteCmd = "cat > /home/zuoendeng/duelspot/update/version.json <<'JSON'" + "`n" + $json + "`nJSON`n" +
    "curl -s -o /dev/null -w 'local_version=%{http_code}\n' http://127.0.0.1:7001/version.json"
ssh -T -i $Key -o StrictHostKeyChecking=no $Vps $remoteCmd
if ($LASTEXITCODE -ne 0) { throw "写入 version.json 失败" }

Write-Host "发布完成：$BaseUrl/version.json"
Write-Host "sha256 = $hash"
