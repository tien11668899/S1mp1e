# Writes THIRD-PARTY-NOTICES.txt: every crate compiled into s1mp1e.exe (normal dependencies for Windows x64, build and
# dev dependencies left out), its licence, and the licence texts its package ships. Identical texts are printed once;
# a package that ships no licence file gets the standard text of its licence.
# Reads only what cargo already has (no network). Keep this file ASCII: Windows PowerShell reads scripts as ANSI.
#
#   powershell -File scripts\third-party-notices.ps1 [-Out <file>]

param([string]$Out = (Join-Path (Split-Path -Parent $PSScriptRoot) 'target\THIRD-PARTY-NOTICES.txt'))

$ErrorActionPreference = 'Stop'
$crate = Split-Path -Parent $PSScriptRoot
Push-Location $crate
try {
    $json = cargo metadata --format-version 1 --filter-platform x86_64-pc-windows-msvc --offline
    if ($LASTEXITCODE -ne 0) { throw 'cargo metadata failed' }
} finally { Pop-Location }
$meta = $json | ConvertFrom-Json

$byId = @{}
foreach ($p in $meta.packages) { $byId[$p.id] = $p }
$nodes = @{}
foreach ($n in $meta.resolve.nodes) { $nodes[$n.id] = $n }

# what ships: the root's normal dependencies, transitively
$seen = New-Object 'System.Collections.Generic.HashSet[string]'
$queue = New-Object 'System.Collections.Generic.Queue[string]'
$queue.Enqueue($meta.resolve.root)
while ($queue.Count -gt 0) {
    $id = $queue.Dequeue()
    foreach ($d in $nodes[$id].deps) {
        $normal = @($d.dep_kinds | Where-Object { $null -eq $_.kind }).Count -gt 0
        if ($normal -and $seen.Add($d.pkg)) { $queue.Enqueue($d.pkg) }
    }
}

$mitText = @'
Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
'@

$crates = $seen | ForEach-Object { $byId[$_] } | Sort-Object name, version
$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('S1mp1e uses the following open-source software. Each is listed with its licence; the licence texts')
[void]$sb.AppendLine('its package ships follow it (a text already printed above is referred to, not repeated).')
[void]$sb.AppendLine('S1mp1e itself is under the MIT License (LICENSE). NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR')
[void]$sb.AppendLine('ASSOCIATED WITH MOJANG OR MICROSOFT.')
[void]$sb.AppendLine()
$printed = @{}
$apacheAt = $null
$sha = [System.Security.Cryptography.SHA256]::Create()

# the first Apache-2.0 text in the output, for packages that ship none
foreach ($c in $crates) {
    $dir = Split-Path -Parent $c.manifest_path
    $f = Get-ChildItem -LiteralPath $dir -File | Where-Object { $_.Name -match '^LICEN[CS]E[-_.]?APACHE' } | Select-Object -First 1
    if ($f) { $apacheAt = "$($c.name) $($c.version) ($($f.Name))"; break }
}

foreach ($c in $crates) {
    [void]$sb.AppendLine('=' * 100)
    $lic = if ($c.license) { $c.license } elseif ($c.license_file) { "see $($c.license_file)" } else { 'unspecified' }
    [void]$sb.AppendLine("$($c.name) $($c.version) - $lic")
    if ($c.repository) { [void]$sb.AppendLine($c.repository) }
    $dir = Split-Path -Parent $c.manifest_path
    $files = Get-ChildItem -LiteralPath $dir -File | Where-Object { $_.Name -match '^(LICEN[CS]E|COPYING|NOTICE)' } | Sort-Object Name
    if (-not $files) {
        $holder = if ($c.authors) { ($c.authors | ForEach-Object { $_ -replace '\s*<[^>]*>', '' }) -join ', ' } else { "the $($c.name) developers" }
        [void]$sb.AppendLine()
        if ($lic -match 'MIT') {
            [void]$sb.AppendLine('--- MIT License (standard text; the package ships no licence file)')
            [void]$sb.AppendLine("Copyright (c) $holder")
            [void]$sb.AppendLine()
            [void]$sb.AppendLine($mitText.Trim())
        } elseif ($lic -match 'Apache-2.0' -and $apacheAt) {
            [void]$sb.AppendLine("--- Apache License 2.0 (the package ships no licence file): the text is printed under $apacheAt.")
        } else {
            [void]$sb.AppendLine("(the package ships no licence file: $lic, by $holder)")
        }
    }
    foreach ($f in $files) {
        $text = [System.IO.File]::ReadAllText($f.FullName).Trim()
        $key = [System.BitConverter]::ToString($sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($text)))
        [void]$sb.AppendLine()
        if ($printed.ContainsKey($key)) {
            [void]$sb.AppendLine("$($f.Name): the same text as $($printed[$key]).")
        } else {
            $printed[$key] = "$($c.name) $($c.version) ($($f.Name))"
            [void]$sb.AppendLine("--- $($f.Name)")
            [void]$sb.AppendLine($text)
        }
    }
    [void]$sb.AppendLine()
}
New-Item -ItemType Directory -Force (Split-Path -Parent $Out) | Out-Null
[System.IO.File]::WriteAllText($Out, $sb.ToString(), (New-Object System.Text.UTF8Encoding($true)))
Write-Host "$($crates.Count) crates -> $Out ($([math]::Round((Get-Item $Out).Length / 1KB)) KB)"
