<#
.SYNOPSIS
Install or update PolarBot on Windows as the Scheduled Task \PolarSystems\PolarBot, which
starts at boot and runs as NT AUTHORITY\LOCAL SERVICE.

.DESCRIPTION
Run elevated from the staging directory that holds polarbot.jar next to deploy\
(PolarInstall lays it out like that):
  powershell -NoProfile -ExecutionPolicy Bypass -File deploy\windows\install.ps1 -Jre DIR
      install/update the JRE, jar, config and task. DIR is a java.home (with
      bin\java.exe); it is copied to %ProgramFiles%\PolarSystems\jre. Without -Jre an
      installed %ProgramFiles%\PolarSystems\jre is kept.
  ... install.ps1 -TokenFile F
      set the Discord token from the file F (the token alone) instead of the hidden
      prompt. Without it the stored token is kept, or asked for when there is none.
  ... install.ps1 -Uninstall [-Purge]
      stop and remove the task, %ProgramFiles%\PolarSystems\PolarBot and the JRE; -Purge
      also removes %ProgramData%\PolarBot (config, token, database, backups, logs).
The token is stored, never echoed, as %ProgramData%\PolarBot\credentials\discord_token,
readable only by SYSTEM, Administrators and LOCAL SERVICE. It is not encrypted at rest.
PowerShell 5.1, pure ASCII.
#>
[CmdletBinding()]
param(
    [string]$Jre,
    [string]$TokenFile,
    [switch]$Uninstall,
    [switch]$Purge
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2

# SIDs, so that non-English Windows (localized account names) works too.
$SidSystem = 'S-1-5-18'
$SidAdmins = 'S-1-5-32-544'
$SidLocalService = 'S-1-5-19'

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
$DataDir = Join-Path $BaseDir 'data'
$BackupDir = Join-Path $BaseDir 'backups'
$LogDir = Join-Path $BaseDir 'logs'
$TokenDest = Join-Path $CredDir 'discord_token'
# What identifies the bot's processes in their command lines.
$JarMarker = 'PolarBot\polarbot.jar'

# The directory ACLs, as SID=FileSystemRights; every grant is inherited by new subfolders
# and files, and nothing else is in the DACL (inheritance from the parent off).
$GrantsAdmin = @("$SidSystem=FullControl", "$SidAdmins=FullControl")
$GrantsBase = $GrantsAdmin + "$SidLocalService=ReadAndExecute"
$GrantsCred = $GrantsAdmin + "$SidLocalService=Read"
$GrantsService = $GrantsAdmin + "$SidLocalService=Modify"
# What LOCAL SERVICE may hold on the stored token: read (and execute) only.
$TokenRightsAllowed = [int]([Security.AccessControl.FileSystemRights]'ReadAndExecute, Synchronize')

# Set once the task is stopped, for the rollback hints on failure or interruption.
$script:Stopped = $false
$script:Backup = ''

# Runs icacls; native stderr must not become a terminating error under 'Stop'.
function Invoke-IcaclsCommand {
    param([string]$Path, [string[]]$Arguments)
    $ErrorActionPreference = 'Continue'
    $out = & icacls.exe $Path @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw ('icacls {0} failed: {1}' -f $Path, (($out | ForEach-Object { "$_" }) -join ' ')) }
}

# True when java.exe at $Path starts; any failure to start it is $false.
function Test-Java {
    param([string]$Path)
    try {
        if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $false }
        $ErrorActionPreference = 'Continue'
        & $Path -version 2>&1 | Out-Null
        return ($LASTEXITCODE -eq 0)
    } catch {
        return $false
    }
}

function Get-OwnerSid {
    param([string]$Path)
    (Get-Acl -LiteralPath $Path).GetOwner([Security.Principal.SecurityIdentifier]).Value
}

function Test-AdminOwner {
    param([string]$Path)
    $owner = Get-OwnerSid $Path
    return ($owner -eq $SidSystem -or $owner -eq $SidAdmins)
}

# A protected DACL holding exactly $Grants (SID=Rights), each inherited by subfolders and files.
function Get-DirectorySecurity {
    param([string[]]$Grants)
    $sec = New-Object Security.AccessControl.DirectorySecurity
    $sec.SetAccessRuleProtection($true, $false)
    foreach ($g in $Grants) {
        $sid, $rights = $g.Split('=')
        $rule = New-Object Security.AccessControl.FileSystemAccessRule(
            (New-Object Security.Principal.SecurityIdentifier($sid)),
            [Security.AccessControl.FileSystemRights]$rights,
            [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit',
            [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow)
        $sec.AddAccessRule($rule)
    }
    return $sec
}

# Creates the directory when missing, else refuses a link or a non-directory.
function Initialize-DirectoryEntry {
    param([string]$Path)
    Assert-NotReparsePoint $Path
    if (Test-Path -LiteralPath $Path -PathType Container) { return $false }
    if (Test-Path -LiteralPath $Path) { throw ('{0} exists and is not a directory' -f $Path) }
    New-Item -ItemType Directory -Path $Path | Out-Null
    return $true
}

# For a directory LOCAL SERVICE cannot write to (base, credentials, backups): on every run
# the owner becomes Administrators (this directory only) and the whole DACL is replaced by
# $Grants, so a directory squatted or changed by someone else is taken back.
function Initialize-AdminDirectory {
    param([string]$Path, [string[]]$Grants)
    [void](Initialize-DirectoryEntry $Path)
    Invoke-IcaclsCommand $Path @('/setowner', "*$SidAdmins")
    Set-Acl -LiteralPath $Path -AclObject (Get-DirectorySecurity $Grants)
}

# True when the DACL has LOCAL SERVICE Modify, inherited by subfolders and files, as its own ACE.
function Test-ServiceModifyGrant {
    param([string]$Path)
    $modify = [int][Security.AccessControl.FileSystemRights]::Modify
    foreach ($r in (Get-Acl -LiteralPath $Path).GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier])) {
        if ($r.IdentityReference.Value -eq $SidLocalService -and
            $r.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow -and
            ([int]$r.FileSystemRights -band $modify) -eq $modify -and
            $r.InheritanceFlags -eq [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit' -and
            $r.PropagationFlags -eq [Security.AccessControl.PropagationFlags]::None) { return $true }
    }
    return $false
}

# For the data and logs directories, which LOCAL SERVICE writes to: never re-owned and never
# re-ACLed recursively. A new directory gets the protected $GrantsService DACL; an existing
# one must be owned by SYSTEM or Administrators; a missing LOCAL SERVICE Modify grant is
# added to the directory itself (no /T). A DACL that still inherits from the parent is
# replaced by the protected one.
function Initialize-ServiceDirectory {
    param([string]$Path)
    if (Initialize-DirectoryEntry $Path) {
        Invoke-IcaclsCommand $Path @('/setowner', "*$SidAdmins")
        Set-Acl -LiteralPath $Path -AclObject (Get-DirectorySecurity $GrantsService)
        return
    }
    if (-not (Test-AdminOwner $Path)) {
        throw ('{0} is owned by {1}, not SYSTEM or Administrators; remove it and run again' -f $Path, (Get-OwnerSid $Path))
    }
    if (-not (Get-Acl -LiteralPath $Path).AreAccessRulesProtected) {
        Set-Acl -LiteralPath $Path -AclObject (Get-DirectorySecurity $GrantsService)
    } elseif (-not (Test-ServiceModifyGrant $Path)) {
        Invoke-IcaclsCommand $Path @('/grant', "*${SidLocalService}:(OI)(CI)M")
    }
}

# True when the stored token is owned by SYSTEM or Administrators and only SYSTEM,
# Administrators and (with read rights) LOCAL SERVICE are allowed anything on it.
function Test-TokenAcl {
    param([string]$Path)
    if (-not (Test-AdminOwner $Path)) { return $false }
    foreach ($r in (Get-Acl -LiteralPath $Path).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($r.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow) { continue }
        $sid = $r.IdentityReference.Value
        if ($sid -eq $SidSystem -or $sid -eq $SidAdmins) { continue }
        if ($sid -eq $SidLocalService -and ([int]$r.FileSystemRights -band (-bnot $TokenRightsAllowed)) -eq 0) { continue }
        return $false
    }
    return $true
}

function Test-ReparsePoint {
    param([string]$Path)
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    return ($null -ne $item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)
}

function Assert-NotReparsePoint {
    param([string]$Path)
    if (Test-ReparsePoint $Path) { throw ('{0} is a junction or symbolic link; remove it and run again' -f $Path) }
}

# Deletes a file or directory tree without ever following a junction or symbolic link
# inside it (the data and logs directories are writable by LOCAL SERVICE): a link is
# removed as a link. Remove-Item -Recurse in 5.1 can walk into a junction's target.
function Invoke-DeleteTree {
    param([string]$Path)
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if ($null -ne $item) { Invoke-DeleteItem $item }
}

# Invoke-DeleteTree for an item already listed (a dangling link has no Get-Item result).
function Invoke-DeleteItem {
    param([IO.FileSystemInfo]$Item)
    # The attributes as they are now, not as listed: the entry may have become a link since.
    $Item.Refresh()
    $isLink = ($Item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0
    if ($Item -is [IO.DirectoryInfo]) {
        if (-not $isLink) {
            foreach ($child in @(Get-ChildItem -LiteralPath $Item.FullName -Force)) { Invoke-DeleteItem $child }
            if (($Item.Attributes -band [IO.FileAttributes]::ReadOnly) -ne 0) {
                $Item.Attributes = [IO.FileAttributes]([int]$Item.Attributes -band (-bnot [int][IO.FileAttributes]::ReadOnly))
            }
        }
        [IO.Directory]::Delete($Item.FullName, $false)
    } else {
        if (-not $isLink -and ($Item.Attributes -band [IO.FileAttributes]::ReadOnly) -ne 0) {
            $Item.Attributes = [IO.FileAttributes]([int]$Item.Attributes -band (-bnot [int][IO.FileAttributes]::ReadOnly))
        }
        [IO.File]::Delete($Item.FullName)
    }
}

function Get-BotProcess {
    param([string]$Name, [string]$Marker)
    @(Get-CimInstance -ClassName Win32_Process -Filter ("Name = '{0}'" -f $Name) | Where-Object {
        $null -ne $_.CommandLine -and $_.CommandLine.IndexOf($Marker, [StringComparison]::OrdinalIgnoreCase) -ge 0
    })
}

# The cmd.exe running the launcher loop: "cmd.exe /d /c ""<launcher>""" as the task starts it.
function Get-LauncherProcess {
    @(Get-BotProcess 'cmd.exe' $Launcher | Where-Object { $_.CommandLine -match '(?i)\s/c\s' })
}

# Stops the task, waits up to 20 s for the bot's java.exe to exit, then kills what is
# left (the launcher's loop would start java again), so the jar and database can change.
function Invoke-StopBot {
    $task = Get-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName -ErrorAction SilentlyContinue
    if ($null -ne $task) { Stop-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName }
    $deadline = (Get-Date).AddSeconds(20)
    while (@(Get-BotProcess 'java.exe' $JarMarker).Count -gt 0 -and (Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 1
    }
    $procs = @(Get-LauncherProcess) + @(Get-BotProcess 'java.exe' $JarMarker)
    foreach ($p in $procs) {
        Write-Host ('   ending {0} (pid {1})' -f $p.Name, $p.ProcessId)
        Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
    }
    $deadline = (Get-Date).AddSeconds(10)
    while (@(Get-BotProcess 'java.exe' $JarMarker).Count -gt 0) {
        if ((Get-Date) -ge $deadline) { throw 'PolarBot (java.exe) did not stop' }
        Start-Sleep -Seconds 1
    }
}

# The token from the file: all of it minus one trailing CRLF or LF.
function Read-TokenFile {
    param([string]$Path)
    $bytes = [IO.File]::ReadAllBytes($Path)
    try {
        $text = (New-Object Text.UTF8Encoding($false, $true)).GetString($bytes)
    } catch {
        throw 'token file must contain only the token'
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
    }
    # Notepad (before Windows 10 1903) starts UTF-8 files with a byte order mark.
    if ($text.Length -gt 0 -and $text[0] -eq [char]0xFEFF) { $text = $text.Substring(1) }
    if ($text.EndsWith("`r`n", [StringComparison]::Ordinal)) {
        $text = $text.Substring(0, $text.Length - 2)
    } elseif ($text.EndsWith("`n", [StringComparison]::Ordinal)) {
        $text = $text.Substring(0, $text.Length - 1)
    }
    if ($text.Length -eq 0 -or $text -match '[\x00-\x1F\x7F]') { throw 'token file must contain only the token' }
    return $text
}

# The token from a hidden prompt, converted in memory; the BSTR copy is zeroed.
function Read-TokenPrompt {
    $secure = Read-Host -Prompt 'Token' -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        $text = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
        $secure.Dispose()
    }
    if ($null -eq $text -or $text.Length -eq 0) { throw 'empty token' }
    if ($text -match '[\x00-\x1F\x7F]') { throw 'the token must be one line' }
    return $text
}

# Writes the token (UTF-8, no BOM, no newline) to a new file in the credentials directory
# and renames it over the old one; the file inherits the directory's ACL.
function Write-Token {
    param([string]$Token)
    if (Test-Path -LiteralPath $TokenDest -PathType Container) { throw ('{0} is a directory; remove it and run again' -f $TokenDest) }
    $tmp = Join-Path $CredDir ('.discord_token.{0}.tmp' -f [Guid]::NewGuid().ToString('N'))
    $bytes = [Text.Encoding]::UTF8.GetBytes($Token)
    try {
        [IO.File]::WriteAllBytes($tmp, $bytes)
        Move-Item -LiteralPath $tmp -Destination $TokenDest -Force
        # Elevated, the default owner may be the user account; Test-TokenAcl wants Administrators.
        Invoke-IcaclsCommand $TokenDest @('/setowner', "*$SidAdmins")
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        if (Test-Path -LiteralPath $tmp) { [IO.File]::Delete($tmp) }
    }
}

# Copies $Source to $Dest via $Dest.new, so a half-written file never replaces a good one.
function Copy-Atomic {
    param([string]$Source, [string]$Dest)
    $new = $Dest + '.new'
    Copy-Item -LiteralPath $Source -Destination $new -Force
    Move-Item -LiteralPath $new -Destination $Dest -Force
}

function Write-RollbackHint {
    [Console]::Error.WriteLine('   PolarBot is stopped. To go back to the previous version (elevated PowerShell):')
    if (Test-Path -LiteralPath ($Jar + '.prev')) {
        [Console]::Error.WriteLine(("     Copy-Item '{0}.prev' '{0}' -Force" -f $Jar))
    }
    if ($script:Backup -ne '') {
        [Console]::Error.WriteLine(('     restore the database from {0}' -f $script:Backup))
    }
    if (Test-Path -LiteralPath ($JreDir + '.old')) {
        [Console]::Error.WriteLine(("     the previous JRE is in {0}.old: if {0} is missing or broken, move it back to {0}" -f $JreDir))
    }
    [Console]::Error.WriteLine(("     Start-ScheduledTask -TaskPath '{0}' -TaskName {1}   (log: {2})" -f $TaskPath, $TaskName, (Join-Path $LogDir 'polarbot.log')))
}

try {
    if ($Purge -and -not $Uninstall) { throw '-Purge needs -Uninstall' }
    if ($Uninstall -and $TokenFile -ne '') { throw '-TokenFile cannot be combined with -Uninstall' }
    if ($Uninstall -and $Jre -ne '') { throw '-Jre cannot be combined with -Uninstall' }

    if ($env:OS -ne 'Windows_NT') { throw 'this script is for Windows (macOS: deploy/macos/install.sh, Linux: deploy/install.sh)' }
    $principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'run this from PowerShell opened as Administrator'
    }

    if ($Uninstall) {
        Write-Host '== Removing PolarBot'
        Invoke-StopBot
        if ($null -ne (Get-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName -ErrorAction SilentlyContinue)) {
            Unregister-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName -Confirm:$false
        }
        # The task folder goes too when nothing else is in it.
        try {
            $sched = New-Object -ComObject Schedule.Service
            $sched.Connect()
            $sched.GetFolder('\').DeleteFolder($TaskPath.Trim('\'), 0)
        } catch {
            Write-Verbose ('task folder {0} kept: {1}' -f $TaskPath, $_.Exception.Message)
        }
        foreach ($p in $OptDir, $JreDir, ($JreDir + '.new'), ($JreDir + '.old')) { Invoke-DeleteTree $p }
        if ((Test-Path -LiteralPath $PsDir) -and @(Get-ChildItem -LiteralPath $PsDir -Force).Count -eq 0) {
            [IO.Directory]::Delete($PsDir, $false)
        }
        if ($Purge) {
            Invoke-DeleteTree $BaseDir
            Write-Host ('   removed the task {0}{1}, {2}, {3} and {4}' -f $TaskPath, $TaskName, $OptDir, $JreDir, $BaseDir)
        } else {
            Write-Host ('   removed the task {0}{1}, {2} and {3}; kept {4} (-Purge removes it)' -f $TaskPath, $TaskName, $OptDir, $JreDir, $BaseDir)
        }
        exit 0
    }

    # Paths given on the command line are relative to the caller's directory.
    $cwd = (Get-Location).ProviderPath
    $token = $null
    if ($TokenFile -ne '') {
        $TokenFile = [IO.Path]::GetFullPath([IO.Path]::Combine($cwd, $TokenFile))
        if (-not (Test-Path -LiteralPath $TokenFile -PathType Leaf)) { throw ('token file {0} not found' -f $TokenFile) }
        $token = Read-TokenFile $TokenFile
    }
    $jreSource = ''
    if ($Jre -ne '') {
        $jreSource = [IO.Path]::GetFullPath([IO.Path]::Combine($cwd, $Jre)).TrimEnd('\')
        if (-not (Test-Path -LiteralPath $jreSource -PathType Container)) { throw ('-Jre: {0} is not a directory' -f $jreSource) }
        if (-not (Test-Path -LiteralPath (Join-Path $jreSource 'bin\java.exe') -PathType Leaf)) { throw ('-Jre: no bin\java.exe in {0}' -f $jreSource) }
        # Already the installed JRE: nothing to copy.
        if ($jreSource -ieq $JreDir) { $jreSource = '' }
    } elseif (-not (Test-Path -LiteralPath $Java -PathType Leaf)) {
        throw ('no JRE: {0} not found; pass -Jre DIR (a java.home with bin\java.exe)' -f $Java)
    }

    $stage = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $jarSource = Join-Path $stage 'polarbot.jar'
    $launcherSource = Join-Path $PSScriptRoot 'run-polarbot.cmd'
    $configSource = Join-Path $PSScriptRoot 'config.toml'
    if (-not (Test-Path -LiteralPath $jarSource -PathType Leaf)) { throw ('{0} not found (it belongs next to the deploy\ folder)' -f $jarSource) }
    foreach ($f in $launcherSource, $configSource) {
        if (-not (Test-Path -LiteralPath $f -PathType Leaf)) { throw ('{0} missing' -f $f) }
    }
    foreach ($d in $BaseDir, $CredDir, $DataDir, $BackupDir, $LogDir) { Assert-NotReparsePoint $d }

    Write-Host ('== Stopping {0}{1}' -f $TaskPath, $TaskName)
    Invoke-StopBot
    $script:Stopped = $true

    Write-Host ('== Directories in {0}' -f $BaseDir)
    # The base directory first and protected at once, before anything is put in it (the
    # default ProgramData ACL lets every user create and read files in a new subfolder).
    Initialize-AdminDirectory $BaseDir $GrantsBase
    # LOCAL SERVICE can only read the credentials, so it cannot replace the token or plant
    # links next to it.
    Initialize-AdminDirectory $CredDir $GrantsCred
    # Administrators and SYSTEM only: the copies are taken from a directory LOCAL SERVICE controls.
    Initialize-AdminDirectory $BackupDir $GrantsAdmin
    # Written by the bot; only these directories get an ACL, never the files inside them.
    Initialize-ServiceDirectory $DataDir
    Initialize-ServiceDirectory $LogDir

    # Database backup before the new jar can migrate it. Rolling back means: stop the task,
    # put polarbot.jar.prev back, restore this backup, start the task.
    $db = Join-Path $DataDir 'polarbot.db'
    if ((Test-Path -LiteralPath $db -PathType Leaf) -and -not (Test-ReparsePoint $db)) {
        $stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
        $script:Backup = Join-Path $BackupDir ('polarbot-{0}.db' -f $stamp)
        Write-Host ('== Backing up the database -> {0}' -f $script:Backup)
        # The task is stopped, so the WAL has been checkpointed or is copied alongside.
        # Only regular files, never a link.
        foreach ($suffix in '', '-wal', '-shm') {
            $f = $db + $suffix
            if ((Test-Path -LiteralPath $f -PathType Leaf) -and -not (Test-ReparsePoint $f)) {
                Copy-Item -LiteralPath $f -Destination ($script:Backup + $suffix)
            }
        }
        # Keep the 10 newest backups (the names sort by time).
        $old = @(Get-ChildItem -LiteralPath $BackupDir -File | Where-Object { $_.Name -match '^polarbot-\d{8}T\d{6}Z\.db$' } |
            Sort-Object -Property Name -Descending | Select-Object -Skip 10)
        foreach ($o in $old) {
            foreach ($suffix in '', '-wal', '-shm') { Invoke-DeleteTree ($o.FullName + $suffix) }
        }
    }

    if (-not (Test-Path -LiteralPath $PsDir)) { New-Item -ItemType Directory -Path $PsDir | Out-Null }
    if ($jreSource -ne '') {
        Write-Host ('== JRE {0} -> {1}' -f $jreSource, $JreDir)
        Invoke-DeleteTree ($JreDir + '.new')
        Invoke-DeleteTree ($JreDir + '.old')
        Copy-Item -LiteralPath $jreSource -Destination ($JreDir + '.new') -Recurse
        if (Test-Path -LiteralPath $JreDir) { Move-Item -LiteralPath $JreDir -Destination ($JreDir + '.old') }
        Move-Item -LiteralPath ($JreDir + '.new') -Destination $JreDir
        # The previous JRE stays as jre.old until the new one is known to run.
        if (-not (Test-Java $Java)) {
            Invoke-DeleteTree $JreDir
            if (Test-Path -LiteralPath ($JreDir + '.old')) { Move-Item -LiteralPath ($JreDir + '.old') -Destination $JreDir }
            throw ('the new JRE ({0}) does not run; the previous JRE (if any) was put back' -f $Java)
        }
        Invoke-DeleteTree ($JreDir + '.old')
    } else {
        Write-Host ('== JRE: keeping {0}' -f $JreDir)
        if (-not (Test-Java $Java)) { throw ('{0} does not run; pass -Jre DIR' -f $Java) }
    }

    Write-Host ('== Jar -> {0}' -f $OptDir)
    if (-not (Test-Path -LiteralPath $OptDir)) { New-Item -ItemType Directory -Path $OptDir | Out-Null }
    if (Test-Path -LiteralPath $Jar -PathType Leaf) { Copy-Item -LiteralPath $Jar -Destination ($Jar + '.prev') -Force }
    Copy-Atomic $jarSource $Jar
    Copy-Atomic $launcherSource $Launcher

    Write-Host ('== Config -> {0}' -f $ConfigFile)
    if (-not (Test-Path -LiteralPath $ConfigFile)) {
        Copy-Item -LiteralPath $configSource -Destination $ConfigFile
        # It inherits the base directory's ACL; the owner is Administrators, not the user.
        Invoke-IcaclsCommand $ConfigFile @('/setowner', "*$SidAdmins")
    } else {
        # The bot reads it as LOCAL SERVICE: refuse one someone else owns or has extra rights on.
        $configExplicit = @((Get-Acl -LiteralPath $ConfigFile).GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier]))
        if ((Test-ReparsePoint $ConfigFile) -or -not (Test-Path -LiteralPath $ConfigFile -PathType Leaf) -or
            -not (Test-AdminOwner $ConfigFile) -or $configExplicit.Count -ne 0) {
            throw ('config.toml has unexpected permissions: fix or remove {0}' -f $ConfigFile)
        }
        Write-Host ('   {0} exists, leaving it' -f $ConfigFile)
    }

    # An explicit -TokenFile always sets the token.
    if ($null -ne $token) {
        Write-Host ('== Discord bot token (from {0})' -f $TokenFile)
        Write-Token $token
        $token = $null
        Write-Host ('   stored in {0}' -f $TokenDest)
    } elseif (-not (Test-Path -LiteralPath $TokenDest)) {
        Write-Host '== Discord bot token (input hidden, paste then Enter)'
        Write-Token (Read-TokenPrompt)
        Write-Host ('   stored in {0}' -f $TokenDest)
    } else {
        if ((Test-ReparsePoint $TokenDest) -or -not (Test-Path -LiteralPath $TokenDest -PathType Leaf)) {
            throw ('{0} is not a regular file; set the token again with -TokenFile' -f $TokenDest)
        }
        # Like macOS refusing a token not owned by root: someone else may have put it there.
        if (-not (Test-TokenAcl $TokenDest)) { throw 'stored token has unexpected permissions; set it again with -TokenFile' }
        Write-Host ('   keeping the stored token in {0}' -f $TokenDest)
    }

    Write-Host ('== Scheduled Task {0}{1}' -f $TaskPath, $TaskName)
    # The account name in this Windows' language, from the SID.
    $localService = (New-Object Security.Principal.SecurityIdentifier($SidLocalService)).Translate([Security.Principal.NTAccount]).Value
    # cmd.exe runs the launcher, its path quoted (it has spaces: Program Files).
    $action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\cmd.exe" -Argument ('/d /c ""{0}""' -f $Launcher)
    $trigger = New-ScheduledTaskTrigger -AtStartup
    $taskPrincipal = New-ScheduledTaskPrincipal -UserId $localService -LogonType ServiceAccount -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable -MultipleInstances IgnoreNew -Priority 5
    Register-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName -Action $action -Trigger $trigger -Principal $taskPrincipal -Settings $settings -Force | Out-Null
    Start-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName
    $script:Stopped = $false
    Start-Sleep -Seconds 3
    Write-Host ('   state: {0}' -f (Get-ScheduledTask -TaskPath $TaskPath -TaskName $TaskName).State)

    Write-Host ''
    Write-Host ('== Done. Config: {0}, data: {1}, log: {2}' -f $ConfigFile, $DataDir, (Join-Path $LogDir 'polarbot.log'))
    Write-Host ("   start again after a configuration error: Start-ScheduledTask -TaskPath '{0}' -TaskName {1}" -f $TaskPath, $TaskName)
} catch {
    [Console]::Error.WriteLine(('error: {0}' -f $_.Exception.Message))
    exit 1
} finally {
    # Also reached on Ctrl+C, when no catch block runs.
    if ($script:Stopped) { Write-RollbackHint }
}
exit 0
