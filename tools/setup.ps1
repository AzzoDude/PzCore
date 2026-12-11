param(
    [string]$GameDir,
    [string]$AgentJar,
    [string]$ModsDir,
    [switch]$Workshop,
    [switch]$SkipSteamCmd,
    [switch]$ForceSteamCmdUpdate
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
    $Candidates = if ($Workshop) {
        @(
            (Join-Path $PSScriptRoot 'pz-agent-workshop.jar'),
            (Join-Path $PSScriptRoot 'pz-agent.jar'),
            (Join-Path $Root 'java\pz-agent\build\libs\workshop\pz-agent.jar')
        )
    } else {
        @(
            (Join-Path $PSScriptRoot 'pz-agent-sdk.jar'),
            (Join-Path $Root 'java\pz-agent\build\libs\pz-agent-sdk.jar')
        )
    }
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
        throw 'agent jar not found. Pass -AgentJar or build it first.'
    }
    New-Item -ItemType Directory -Force -Path $PzCoreHome | Out-Null
    $InstalledAgent = Join-Path $PzCoreHome 'pz-agent.jar'
    Copy-Item -LiteralPath $Source -Destination $InstalledAgent -Force
    Write-Ok $InstalledAgent
    Write-Ok "game mods: $(Join-Path $env:USERPROFILE 'Zomboid\mods')"

    if (-not $Workshop -and -not $SkipSteamCmd) {
        Write-Step 'Installing SteamCMD (SDK workshop downloads)'
        $SteamCmdSourceDir = Join-Path $PSScriptRoot 'steamcmd'
        $SteamCmdSource = Join-Path $SteamCmdSourceDir 'steamcmd.exe'
        if (Test-Path -LiteralPath $SteamCmdSource) {
            $SteamCmdHome = Join-Path $PzCoreHome 'steamcmd'
            New-Item -ItemType Directory -Force -Path $SteamCmdHome | Out-Null
            $InstalledSteamCmd = Join-Path $SteamCmdHome 'steamcmd.exe'
            if (-not (Test-Path -LiteralPath $InstalledSteamCmd)) {
                Copy-Item -Path (Join-Path $SteamCmdSourceDir '*') -Destination $SteamCmdHome -Recurse -Force
            }
            Write-Ok $InstalledSteamCmd
            $UpdatedMarker = Join-Path $SteamCmdHome '.pzcore-updated'
            if ($ForceSteamCmdUpdate -or -not (Test-Path -LiteralPath $UpdatedMarker)) {
                Write-Host '   First run: SteamCMD self-updates now (one-time, may take a few minutes)...'
                & $InstalledSteamCmd '+quit'
                if ($LASTEXITCODE -ne 0) {
                    # The bootstrap run restarts itself after updating and can exit non-zero (7)
                    # despite a successful update; a second run exits cleanly.
                    Write-Host '   SteamCMD restarted after update - running once more...'
                    & $InstalledSteamCmd '+quit'
                    if ($LASTEXITCODE -ne 0) { throw "SteamCMD first-run update failed (exit $LASTEXITCODE)." }
                }
                New-Item -ItemType File -Force -Path $UpdatedMarker | Out-Null
                Write-Ok 'SteamCMD updated'
            }
        } else {
            Write-Host '   steamcmd bootstrap not found next to setup.ps1 - skipping SteamCMD install (older SDK package?)' -ForegroundColor Yellow
        }
    }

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
            -not ($_ -like '-javaagent:*pz-agent.jar') -and
            -not ($_ -like '-javaagent:*pz-agent-sdk.jar') -and
            -not ($_ -like '-javaagent:*pzcore-agent.jar') -and
            -not ($_ -like '-Dpzcore.mods=*')
        }
        $VmArgs += "-javaagent:$InstalledAgent"
        if ($ModsDir) { $VmArgs += "-Dpzcore.mods=$ModsDir" }
        $Launch.vmArgs = @($VmArgs)
        $Text = $Launch | ConvertTo-Json -Depth 10
        [System.IO.File]::WriteAllText($Config, $Text, (New-Object System.Text.UTF8Encoding($false)))
        Write-Ok "$Config (backup: $Backup)"
        $OldAgent = Join-Path $PzCoreHome 'pzcore-agent.jar'
        if (Test-Path -LiteralPath $OldAgent) { Remove-Item -LiteralPath $OldAgent -Force }
    } else {
        throw "No write access to $Config. Run setup as administrator."
    }

    Write-Step 'Verifying with the game runtime'
    $GameJava = Join-Path $GameDir 'jre64\bin\java.exe'
    $Java = if (Test-Path -LiteralPath $GameJava) { $GameJava } else { (Get-Command java).Source }
    $Output = (& $Java "-javaagent:$InstalledAgent" -version 2>&1) -join "`n"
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
