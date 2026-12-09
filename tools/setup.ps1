param(
    [string]$GameDir,
    [string]$AgentJar,
    [string]$ModsDir = (Join-Path $env:USERPROFILE 'Zomboid\PzCore\mods')
)

$ErrorActionPreference = 'Stop'

$Root = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$PzCoreHome = Join-Path $env:USERPROFILE 'Zomboid\PzCore'
$ConfigName = 'ProjectZomboid64.json'

function Write-Step([string]$Message) {
    Write-Host ""
    Write-Host "== $Message" -ForegroundColor Cyan
}

function Write-Ok([string]$Message) {
    Write-Host "   ok    $Message" -ForegroundColor Green
}

function Write-Warn([string]$Message) {
    Write-Host "   warn  $Message" -ForegroundColor Yellow
}

function Test-GameDir([string]$Dir) {
    if (-not $Dir) { return $false }
    $Jar = Join-Path $Dir 'projectzomboid.jar'
    if (-not (Test-Path -LiteralPath $Jar)) { return $false }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $Zip = [System.IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        return $null -ne $Zip.GetEntry('zombie/gameStates/MainScreenState.class')
    } finally {
        $Zip.Dispose()
    }
}

function Find-AgentJar {
    if ($AgentJar) { return $AgentJar }
    $Candidates = @(
        (Join-Path $PSScriptRoot 'pzcore-agent.jar'),
        (Join-Path $Root 'java\pz-agent\build\libs\pzcore-agent.jar')
    )
    foreach ($Candidate in $Candidates) {
        if (Test-Path -LiteralPath $Candidate) { return $Candidate }
    }
    return $null
}

function Test-Writable([string]$Path) {
    try {
        $Stream = [System.IO.File]::Open($Path, 'Open', 'ReadWrite', 'None')
        $Stream.Dispose()
        return $true
    } catch {
        return $false
    }
}

function New-PzCoreShortcut([string]$Game) {
    $Cmd = Join-Path $PSScriptRoot 'PzCore.cmd'
    $Link = Join-Path ([Environment]::GetFolderPath('Desktop')) 'PzCore.lnk'
    $Shell = New-Object -ComObject WScript.Shell
    $Shortcut = $Shell.CreateShortcut($Link)
    $Shortcut.TargetPath = $Cmd
    $Shortcut.WorkingDirectory = $PSScriptRoot
    $Shortcut.IconLocation = "$Game\ProjectZomboid64.exe,0"
    $Shortcut.Description = 'Launch Project Zomboid with PzCore'
    $Shortcut.Save()
    return $Link
}

try {
    Write-Step 'Finding Project Zomboid'
    if (-not $GameDir) { $GameDir = $env:PZ_GAME_DIR }
    if (-not $GameDir) {
        $Steam = (Get-ItemProperty 'HKCU:\Software\Valve\Steam' -ErrorAction SilentlyContinue).SteamPath
        if ($Steam) { $GameDir = Join-Path $Steam 'steamapps\common\ProjectZomboid' }
    }
    if (-not (Test-GameDir $GameDir)) {
        throw 'Project Zomboid not found. Pass -GameDir or set PZ_GAME_DIR.'
    }
    $GameDir = (Resolve-Path -LiteralPath $GameDir).Path
    Write-Ok $GameDir

    Write-Step 'Installing the agent'
    $Source = Find-AgentJar
    if (-not $Source -or -not (Test-Path -LiteralPath $Source)) {
        throw 'pzcore-agent.jar not found. Pass -AgentJar or build it first.'
    }
    New-Item -ItemType Directory -Force -Path $PzCoreHome | Out-Null
    New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
    $InstalledAgent = Join-Path $PzCoreHome 'pzcore-agent.jar'
    Copy-Item -LiteralPath $Source -Destination $InstalledAgent -Force
    Write-Ok $InstalledAgent
    Write-Ok "mods: $ModsDir"

    Write-Step 'Adding the agent to the game launch'
    $Config = Join-Path $GameDir $ConfigName
    if (-not (Test-Path -LiteralPath $Config)) {
        throw "Launch config not found: $Config"
    }
    if (Test-Writable $Config) {
        $Backup = "$Config.pzcore.bak"
        if (-not (Test-Path -LiteralPath $Backup)) {
            Copy-Item -LiteralPath $Config -Destination $Backup
        }
        $Launch = Get-Content -LiteralPath $Config -Raw | ConvertFrom-Json
        $VmArgs = @($Launch.vmArgs) | Where-Object {
            -not ($_ -like '-javaagent:*pzcore-agent.jar') -and -not ($_ -like '-Dpzcore.mods=*')
        }
        $VmArgs += "-javaagent:$InstalledAgent"
        $VmArgs += "-Dpzcore.mods=$ModsDir"
        $Launch.vmArgs = @($VmArgs)
        $Text = $Launch | ConvertTo-Json -Depth 10
        [System.IO.File]::WriteAllText($Config, $Text, (New-Object System.Text.UTF8Encoding($false)))
        Write-Ok "$Config (backup: $Backup)"
    } else {
        Write-Warn "No write access to $Config, creating a desktop shortcut instead"
        Write-Ok (New-PzCoreShortcut $GameDir)
    }

    Write-Step 'Verifying with the game runtime'
    $GameJava = Join-Path $GameDir 'jre64\bin\java.exe'
    $Java = if (Test-Path -LiteralPath $GameJava) { $GameJava } else { (Get-Command java).Source }
    $Output = (& $Java "-Dpzcore.mods=$ModsDir" "-javaagent:$InstalledAgent" -version 2>&1) -join "`n"
    if ($Output -notmatch '\[PzAgent\] loaded') {
        throw "The agent did not load:`n$Output"
    }
    Write-Ok 'agent loaded'

    Write-Host ""
    Write-Host 'Setup complete. Start Project Zomboid normally.' -ForegroundColor Green
    Write-Host 'Re-run setup after a game update, it replaces the launch config.'
} catch {
    Write-Host ""
    Write-Host "Setup failed: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
