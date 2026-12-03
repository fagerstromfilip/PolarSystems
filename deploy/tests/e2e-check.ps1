<#
.SYNOPSIS
Assertions for the installer end-to-end CI job (.github/workflows/ci.yml, installer-e2e) on
Windows, after a real install through the rendered install.ps1.

.DESCRIPTION
Run elevated:
  powershell -NoProfile -ExecutionPolicy Bypass -File deploy\tests\e2e-check.ps1 -Phase P -TokenFile F -StateDir D
-Phase is one of
  installed    first install: task registered, files in place, token stored with the ACL
               of deploy\windows\install.ps1, the token not in the log
  updated      second run: as installed, plus polarbot.jar.prev and the stored token file
               unchanged (its hash is kept in -StateDir by the installed phase)
  uninstalled  --uninstall: task and program files gone, configuration and token kept
  purged       --uninstall --purge: %ProgramData%\PolarBot gone too
-TokenFile is the file given to --token-file; it is compared, never printed.
PowerShell 5.1, pure ASCII.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('installed', 'updated', 'uninstalled', 'purged')]
    [string]$Phase,
    [Parameter(Mandatory = $true)]
    [string]$TokenFile,
    [Parameter(Mandatory = $true)]
    [string]$StateDir
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2

$SidSystem = 'S-1-5-18'
$SidAdmins = 'S-1-5-32-544'
$SidLocalService = 'S-1-5-19'

# The paths of deploy\windows\install.ps1.
$TaskPath = '\PolarSystems\'
$TaskName = 'PolarBot'
$PsDir = Join-Path $env:ProgramFiles 'PolarSystems'
$JreDir = Join-Path $PsDir 'jre'
$Java = Join-Path $JreDir 'bin\java.exe'
$OptDir = Join-Path $PsDir 'PolarBot'
$Jar = Join-Path $OptDir 'polarbot.jar'
$Launcher = Join-Path $OptDir 'run-polarbot.cmd'
$BaseDir = Join-Path $env:ProgramData 'PolarBot'
$ConfigFile = Join-Path $BaseDir 'config.toml'
$CredDir = Join-Path $BaseDir 'credentials'
$TokenDest = Join-Path $CredDir 'discord_token'
$LogFile = Join-Path (Join-Path $BaseDir 'logs') 'polarbot.log'
$HashState = Join-Path $StateDir 'stored-token.sha256'

$FullControl = [int][Security.AccessControl.FileSystemRights]::FullControl
$Synchronize = [int][Security.AccessControl.FileSystemRights]::Synchronize
$ReadRights = [int][Security.AccessControl.FileSystemRights]::Read
$ReadData = [int][Security.AccessControl.FileSystemRights]::ReadData
$TokenRightsAllowed = [int][Security.AccessControl.FileSystemRights]'ReadAndExecute, Synchronize'

$script:Fails = 0

function Write-Result {
    param([string]$Name, [bool]$Passed)
    if ($Passed) {
        Write-Host ('ok   ' + $Name)
    } else {
        Write-Host ('FAIL ' + $Name)
        $script:Fails++
    }
}

function Get-Sha256 {
    param([string]$Path)
    (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-OwnerSid {
    param([string]$Path)
    (Get-Acl -LiteralPath $Path).GetOwner([Security.Principal.SecurityIdentifier]).Value
}

# The allow rules (explicit and inherited) of $Path's DACL.
function Get-AllowRule {
    param([string]$Path)
    @((Get-Acl -LiteralPath $Path).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) |
        Where-Object { $_.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow })
}

# The credentials directory: owned by Administrators, a protected DACL with exactly SYSTEM and
# Administrators FullControl and LOCAL SERVICE Read. Returns '' or what is wrong.
function Get-CredDirProblem {
    $owner = Get-OwnerSid $CredDir
    if ($owner -ne $SidAdmins) { return "owner is $owner" }
    if (-not (Get-Acl -LiteralPath $CredDir).AreAccessRulesProtected) { return 'the DACL inherits from the parent' }
    $seen = @()
    foreach ($r in (Get-AllowRule $CredDir)) {
        $sid = $r.IdentityReference.Value
        $rights = [int]$r.FileSystemRights
        if ($sid -eq $SidSystem -or $sid -eq $SidAdmins) {
            if (($rights -band $FullControl) -ne $FullControl) { return "$sid has $($r.FileSystemRights), not FullControl" }
        } elseif ($sid -eq $SidLocalService) {
            if (($rights -band (-bnot $Synchronize)) -ne $ReadRights) { return "LOCAL SERVICE has $($r.FileSystemRights), not Read" }
        } else {
            return "unexpected grant to $sid"
        }
        $seen += $sid
    }
    foreach ($sid in $SidSystem, $SidAdmins, $SidLocalService) {
        if ($seen -notcontains $sid) { return "no grant to $sid" }
    }
    return ''
}

# The stored token, as deploy\windows\install.ps1 checks it (Test-TokenAcl): owned by
# Administrators, only SYSTEM, Administrators and LOCAL SERVICE (read only) allowed anything,
# and LOCAL SERVICE able to read it. Returns '' or what is wrong.
function Get-TokenAclProblem {
    $owner = Get-OwnerSid $TokenDest
    if ($owner -ne $SidAdmins) { return "owner is $owner" }
    $serviceReads = $false
    foreach ($r in (Get-AllowRule $TokenDest)) {
        $sid = $r.IdentityReference.Value
        $rights = [int]$r.FileSystemRights
        if ($sid -eq $SidSystem -or $sid -eq $SidAdmins) { continue }
        if ($sid -ne $SidLocalService) { return "unexpected grant to $sid" }
        if (($rights -band (-bnot $TokenRightsAllowed)) -ne 0) { return "LOCAL SERVICE has $($r.FileSystemRights)" }
        if (($rights -band $ReadData) -eq $ReadData) { $serviceReads = $true }
    }
    if (-not $serviceReads) { return 'LOCAL SERVICE cannot read it' }
    return ''
}

# The whole text of a file another process may hold open for writing (the bot's log).
function Read-SharedText {
    param([string]$Path)
    $stream = New-Object IO.FileStream($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]'ReadWrite, Delete')
    try {
        $reader = New-Object IO.StreamReader($stream)
        return $reader.ReadToEnd()
    } finally {
        $stream.Dispose()
    }
}

# Fails when the log holds the token or cannot be read, and with -Required when it does not
# exist; prints only the verdict, never a line of the log.
function Test-LogClean {
    param([string]$Token, [switch]$Required)
    if (-not (Test-Path -LiteralPath $LogFile -PathType Leaf)) {
        if ($Required) {
            Write-Result ('{0} exists (the bot has run since the first install)' -f $LogFile) $false
        } else {
            Write-Host ('note {0} not written yet' -f $LogFile)
        }
        return
    }
    try {
        $text = Read-SharedText $LogFile
    } catch {
        Write-Result ('could not read {0}: {1}' -f $LogFile, $_.Exception.Message) $false
        return
    }
    if ($text.Contains($Token)) {
        Write-Result ('token found in log ({0})' -f $LogFile) $false
    } else {
        Write-Result ('token not in {0}' -f $LogFile) $true
    }
}

if (-not (Test-Path -LiteralPath $TokenFile -PathType Leaf)) { throw ('token file {0} not found' -f $TokenFile) }
$token = [IO.File]::ReadAllText($TokenFile).Trim()
if ($token.Length -eq 0) { throw ('token file {0} is empty' -f $TokenFile) }
if (-not (Test-Path -LiteralPath $StateDir -PathType Container)) { New-Item -ItemType Directory -Path $StateDir | Out-Null }

Write-Host ('== e2e-check {0} (Windows)' -f $Phase)
$task = Get-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName -ErrorAction SilentlyContinue

if ($Phase -eq 'installed' -or $Phase -eq 'updated') {
    Write-Result ('scheduled task {0}{1} registered' -f $TaskPath, $TaskName) ($null -ne $task)
    if ($null -ne $task) {
        Write-Result ('task enabled (state {0})' -f $task.State) ($task.State -ne 'Disabled')
        $boot = @($task.Triggers | Where-Object { $_.CimClass.CimClassName -eq 'MSFT_TaskBootTrigger' })
        Write-Result 'task starts at boot' ($boot.Count -gt 0)
    }
    Write-Result $Jar (Test-Path -LiteralPath $Jar -PathType Leaf)
    Write-Result $Launcher (Test-Path -LiteralPath $Launcher -PathType Leaf)
    Write-Result $Java (Test-Path -LiteralPath $Java -PathType Leaf)
    Write-Result $ConfigFile (Test-Path -LiteralPath $ConfigFile -PathType Leaf)

    $credProblem = Get-CredDirProblem
    Write-Result ('{0} ACL {1}' -f $CredDir, $credProblem) ($credProblem -eq '')
    if (Test-Path -LiteralPath $TokenDest -PathType Leaf) {
        $tokenProblem = Get-TokenAclProblem
        Write-Result ('{0} owner and ACL {1}' -f $TokenDest, $tokenProblem) ($tokenProblem -eq '')
        $stored = Get-Sha256 $TokenDest
        Write-Result 'stored token matches the token file' ($stored -eq (Get-Sha256 $TokenFile))
        if ($Phase -eq 'installed') {
            [IO.File]::WriteAllText($HashState, $stored)
            Write-Result ('hash of {0} recorded' -f $TokenDest) $true
        } else {
            $before = ''
            if (Test-Path -LiteralPath $HashState -PathType Leaf) { $before = [IO.File]::ReadAllText($HashState) }
            Write-Result ('{0} unchanged by the update' -f $TokenDest) ($before -eq $stored)
        }
    } else {
        Write-Result ('{0} exists' -f $TokenDest) $false
    }
    Test-LogClean $token -Required:($Phase -eq 'updated')
    if ($Phase -eq 'updated') {
        Write-Result ($Jar + '.prev') (Test-Path -LiteralPath ($Jar + '.prev') -PathType Leaf)
    }
} elseif ($Phase -eq 'uninstalled') {
    Write-Result ('scheduled task {0}{1} gone' -f $TaskPath, $TaskName) ($null -eq $task)
    Write-Result ('{0} gone' -f $OptDir) (-not (Test-Path -LiteralPath $OptDir))
    Write-Result ('{0} gone' -f $JreDir) (-not (Test-Path -LiteralPath $JreDir))
    Write-Result ('{0} kept' -f $ConfigFile) (Test-Path -LiteralPath $ConfigFile -PathType Leaf)
    Write-Result ('{0} kept' -f $TokenDest) (Test-Path -LiteralPath $TokenDest -PathType Leaf)
    Test-LogClean $token
} else {
    Write-Result ('scheduled task {0}{1} gone' -f $TaskPath, $TaskName) ($null -eq $task)
    Write-Result ('{0} gone' -f $BaseDir) (-not (Test-Path -LiteralPath $BaseDir))
    Write-Result ('{0} gone' -f $OptDir) (-not (Test-Path -LiteralPath $OptDir))
}

if ($script:Fails -ne 0) {
    Write-Host ('{0} failed' -f $script:Fails)
    exit 1
}
Write-Host 'all passed'
exit 0
