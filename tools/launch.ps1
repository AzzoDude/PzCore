param(
    [string]$GameDir,
    [string]$ModsDir = (Join-Path $env:USERPROFILE 'Zomboid\PzCore\mods'),
    [string]$AgentJar,
    [switch]$Stats,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

if (-not $GameDir) { $GameDir = $env:PZ_GAME_DIR }
if (-not $GameDir) {
    $steam = (Get-ItemProperty 'HKCU:\Software\Valve\Steam' -ErrorAction SilentlyContinue).SteamPath
    if ($steam) { $GameDir = Join-Path $steam 'steamapps\common\ProjectZomboid' }
}
if (-not $GameDir -or -not (Test-Path -LiteralPath (Join-Path $GameDir 'projectzomboid.jar'))) {
    throw "Project Zomboid not found. Pass -GameDir or set PZ_GAME_DIR."
}

if (-not $AgentJar) {
    $AgentJar = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\java\pz-agent\build\libs\pzcore-agent.jar'))
}
if (-not (Test-Path -LiteralPath $AgentJar)) {
    throw "Agent jar not found: $AgentJar. Run: java\gradlew.bat :pz-agent:jar"
}

$config = Get-Content -LiteralPath (Join-Path $GameDir 'ProjectZomboid64.json') -Raw | ConvertFrom-Json
$mainClass = $config.mainClass -replace '/', '.'
$classpath = ($config.classpath -join ';')
$vmArgs = @($config.vmArgs)
$vmArgs += "-javaagent:$AgentJar"
$vmArgs += "-Dpzcore.mods=$ModsDir"
if ($Stats) { $vmArgs += '-Dpzcore.stats=true' }

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java).Source }
if (-not (Test-Path -LiteralPath $java)) { $java = (Get-Command java).Source }

$arguments = @($vmArgs) + @('-cp', $classpath, $mainClass)

if ($DryRun) {
    "cd `"$GameDir`""
    "& `"$java`" $($arguments -join ' ')"
    return
}

Push-Location $GameDir
try {
    & $java @arguments
} finally {
    Pop-Location
}
