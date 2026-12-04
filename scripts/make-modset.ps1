# 產生「推薦模組組合」清單 glass-mods/modset-<mc>.json：啟動器開遊戲前照這份清單補齊模組、把版本對齊，
# 「全部更新」也只會把清單裡的模組更新到這裡寫的版本（見 src-tauri/src/default_mods.rs 與 avalonia/Services/ModSetService.cs）。
#
# 用法：powershell -ExecutionPolicy Bypass -File scripts\make-modset.ps1 -Mc 26.3 [-ModsDir <資料夾>] [-Glass <glass jar>]
#   ModsDir 預設 %APPDATA%\.minecraft\s1mp1e-mods\<mc>（啟動器的模組資料夾；.jar.disabled 不算）
#   每個 jar 用 sha512 向 Modrinth 查出它是哪個專案的哪個版本；查不到的（手動放的 jar）會列出來並中止——清單只能放
#   Modrinth 上下載得到的檔案。
#   Glass：和這份清單一起測過的 S1mp1e jar（只記它的 sha256 方便追查，預設 glass-mods\glass-<mc>.jar）。
#
# 改完清單 → 開遊戲實測 → commit + push：大家下次開遊戲就換成新的組合。
param(
    [Parameter(Mandatory = $true)][string]$Mc,
    [string]$ModsDir = "",
    [string]$Glass = ""
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$repo = Split-Path -Parent $PSScriptRoot
if ($ModsDir -eq "") { $ModsDir = Join-Path $env:APPDATA ".minecraft\s1mp1e-mods\$Mc" }
if ($Glass -eq "") { $Glass = Join-Path $repo "glass-mods\glass-$Mc.jar" }
$out = Join-Path $repo "glass-mods\modset-$Mc.json"
$ua = @{ 'User-Agent' = 'S1mp1e-modset-tool/1.0' }

function Read-FabricModJson([string]$jar) {
    $z = [IO.Compression.ZipFile]::OpenRead($jar)
    try {
        $e = $z.GetEntry('fabric.mod.json')
        if ($null -eq $e) { return $null }
        $r = New-Object IO.StreamReader($e.Open(), [Text.Encoding]::UTF8)
        try { $t = $r.ReadToEnd() } finally { $r.Dispose() }
        # 有些模組的 fabric.mod.json 描述裡有真的換行（嚴格 JSON 不接受）：先把字串裡的控制字元換成空白
        $t = [regex]::Replace($t, '[\u0000-\u001f]', ' ')
        return $t | ConvertFrom-Json
    } finally { $z.Dispose() }
}

$jars = Get-ChildItem -LiteralPath $ModsDir -File | Where-Object { $_.Name.ToLower().EndsWith('.jar') } | Sort-Object Name
if ($jars.Count -eq 0) { throw "沒有模組：$ModsDir" }
$items = @()
foreach ($j in $jars) {
    $fmj = Read-FabricModJson $j.FullName
    if ($null -eq $fmj) { throw "不是 Fabric 模組：$($j.Name)" }
    $items += [pscustomobject]@{
        jar = $j; id = [string]$fmj.id; name = [string]$fmj.name
        sha512 = (Get-FileHash -LiteralPath $j.FullName -Algorithm SHA512).Hash.ToLower()
        sha1 = (Get-FileHash -LiteralPath $j.FullName -Algorithm SHA1).Hash.ToLower()
        size = $j.Length
    }
}

# 以 sha512 一次查出每個檔案的 Modrinth 版本
$body = @{ hashes = @($items | ForEach-Object { $_.sha512 }); algorithm = 'sha512' } | ConvertTo-Json -Compress
$vers = Invoke-RestMethod -Method Post -Uri 'https://api.modrinth.com/v2/version_files' -Headers $ua -ContentType 'application/json' -Body $body
$missing = @()
foreach ($it in $items) { if ($null -eq $vers.($it.sha512)) { $missing += $it.jar.Name } }
if ($missing.Count -gt 0) { throw ("Modrinth 上查不到這些檔案（手動放的 jar 不能進清單）：" + ($missing -join ', ')) }

$pids = @($items | ForEach-Object { $vers.($_.sha512).project_id } | Select-Object -Unique)
$idsParam = '[' + (($pids | ForEach-Object { '"' + $_ + '"' }) -join ',') + ']'
$projects = Invoke-RestMethod -Uri ('https://api.modrinth.com/v2/projects?ids=' + [uri]::EscapeDataString($idsParam)) -Headers $ua
$slugOf = @{}; $titleOf = @{}
foreach ($p in $projects) { $slugOf[$p.id] = $p.slug; $titleOf[$p.id] = $p.title }

$mods = @()
foreach ($it in $items) {
    $v = $vers.($it.sha512)
    $f = $v.files | Where-Object { $_.hashes.sha512 -eq $it.sha512 } | Select-Object -First 1
    if ($null -eq $f) { throw "版本 $($v.id) 裡找不到 $($it.jar.Name)" }
    if (-not $f.url.StartsWith('https://cdn.modrinth.com/')) { throw "下載網址不是 Modrinth CDN：$($f.url)" }
    $name = $it.name
    if ([string]::IsNullOrWhiteSpace($name)) { $name = $titleOf[$v.project_id] }
    $mods += [ordered]@{
        id = $it.id
        name = $name
        slug = $slugOf[$v.project_id]
        project = $v.project_id
        version = $v.id
        version_number = $v.version_number
        file = $f.filename
        url = $f.url
        sha1 = $f.hashes.sha1
        sha512 = $f.hashes.sha512
        size = [long]$f.size
    }
}

$glassSha = ""
if (Test-Path -LiteralPath $Glass) { $glassSha = (Get-FileHash -LiteralPath $Glass -Algorithm SHA256).Hash.ToLower() }
$doc = [ordered]@{
    format = 1
    mc = $Mc
    loader = 'fabric'
    updated = (Get-Date).ToString('yyyy-MM-dd')
    tested_with_glass_sha256 = $glassSha
    mods = $mods
}
$json = $doc | ConvertTo-Json -Depth 6
[IO.File]::WriteAllText($out, $json + "`n", (New-Object Text.UTF8Encoding($false)))
"寫入 $out：$($mods.Count) 個模組"
$mods | ForEach-Object { "  {0,-28} {1,-34} {2}" -f $_.id, $_.version_number, $_.file }
