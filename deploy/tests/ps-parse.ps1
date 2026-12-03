# Parse check of every PowerShell script under deploy/ and install/, plus an ASCII check
# (Windows PowerShell 5.1 reads BOM-less files and irm output as ANSI, so both .ps1 files
# and the .cmd launcher must be pure ASCII). Fails on any parse error, on any byte > 0x7F
# in a .ps1 or .cmd file, on a .cmd file with a bare LF line ending, and when no .ps1 is found.
#   powershell -NoProfile -File deploy\tests\ps-parse.ps1   (or pwsh on any OS)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2

$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$fails = 0

# The first offset of a byte > 0x7F, or -1.
function Find-NonAscii([byte[]]$Bytes) {
    for ($i = 0; $i -lt $Bytes.Length; $i++) {
        if ($Bytes[$i] -gt 0x7F) { return $i }
    }
    return -1
}

$scripts = @()
$cmds = @()
foreach ($dir in 'deploy', 'install') {
    $p = Join-Path $root $dir
    if (Test-Path -LiteralPath $p -PathType Container) {
        $scripts += @(Get-ChildItem -LiteralPath $p -Recurse -File -Filter '*.ps1')
        $cmds += @(Get-ChildItem -LiteralPath $p -Recurse -File -Filter '*.cmd')
    }
}
if ($scripts.Count -eq 0) {
    Write-Host 'FAIL no .ps1 files found under deploy/ or install/'
    exit 1
}

foreach ($f in $scripts) {
    $tokens = $null
    $parseErrors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($f.FullName, [ref]$tokens, [ref]$parseErrors)
    $ok = $true
    foreach ($e in @($parseErrors)) {
        if ($null -eq $e) { continue }
        Write-Host ('FAIL {0}:{1}: {2}' -f $f.FullName, $e.Extent.StartLineNumber, $e.Message)
        $ok = $false
    }
    $at = Find-NonAscii ([IO.File]::ReadAllBytes($f.FullName))
    if ($at -ge 0) {
        Write-Host ('FAIL {0}: non-ASCII byte at offset {1}' -f $f.FullName, $at)
        $ok = $false
    }
    if ($ok) { Write-Host ('ok   {0}' -f $f.FullName) } else { $fails++ }
}

foreach ($f in $cmds) {
    $bytes = [IO.File]::ReadAllBytes($f.FullName)
    $ok = $true
    $at = Find-NonAscii $bytes
    if ($at -ge 0) {
        Write-Host ('FAIL {0}: non-ASCII byte at offset {1}' -f $f.FullName, $at)
        $ok = $false
    }
    for ($i = 0; $i -lt $bytes.Length; $i++) {
        if ($bytes[$i] -eq 0x0A -and ($i -eq 0 -or $bytes[$i - 1] -ne 0x0D)) {
            Write-Host ('FAIL {0}: LF without CR at offset {1} (cmd.exe needs CRLF)' -f $f.FullName, $i)
            $ok = $false
            break
        }
    }
    if ($ok) { Write-Host ('ok   {0}' -f $f.FullName) } else { $fails++ }
}

if ($fails -ne 0) {
    Write-Host ('{0} failed' -f $fails)
    exit 1
}
Write-Host 'all passed'
exit 0
