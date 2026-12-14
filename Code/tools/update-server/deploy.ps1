# 一键发布新版本到 VPS（升级分发）
#
# 用法：
#   .\deploy.ps1 -Apk "C:\path\to\app-debug.apk" -VersionCode 22 -VersionName "0.5.2" [-Notes "改动说明"]
#
# 注意：version.json 必须先在本地生成文件再 scp，不能通过 ssh heredoc 传（PowerShell 会吞掉双引号，
#       导致服务器上的 JSON 缺少引号、App 解析失败）。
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

$json = [ordered]@{
    versionCode = $VersionCode
    versionName = $VersionName
    url         = "$BaseUrl/$file"
    sha256      = $hash
    notes       = $Notes
} | ConvertTo-Json
$jsonFile = Join-Path $env:TEMP "duelspot-version-$VersionCode.json"
[System.IO.File]::WriteAllText($jsonFile, $json, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "上传 $Apk ($([math]::Round((Get-Item $Apk).Length/1MB,2)) MB) -> ${Vps}:$remote"
scp -i $Key -o StrictHostKeyChecking=no $Apk "${Vps}:$remote"
if ($LASTEXITCODE -ne 0) { throw "scp APK 失败" }

scp -i $Key -o StrictHostKeyChecking=no $jsonFile "${Vps}:/home/zuoendeng/duelspot/update/version.json"
if ($LASTEXITCODE -ne 0) { throw "scp version.json 失败" }

ssh -T -i $Key -o StrictHostKeyChecking=no $Vps "cat ~/duelspot/update/version.json; curl -s -o /dev/null -w 'local_version=%{http_code}\n' http://127.0.0.1:7001/version.json"

Write-Host "发布完成：$BaseUrl/version.json"
Write-Host "sha256 = $hash"
