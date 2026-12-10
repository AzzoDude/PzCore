param(
    [switch]$Install,
    [switch]$Bundle,
    [string]$Certificate
)

$ErrorActionPreference = 'Stop'

$Root = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$Work = Join-Path $Root 'target\msix'
$Stage = Join-Path $Work 'stage'
$Output = Join-Path $Work 'PzCore.msix'
$BundleOutput = Join-Path $Work 'PzCore.msixbundle'
$Manifest = Join-Path $Root 'assets\AppxManifest.xml'
$Logos = Join-Path $Root 'assets\logo'
$Sdk = 'C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64'
$MakeAppx = Join-Path $Sdk 'makeappx.exe'
$SignTool = Join-Path $Sdk 'signtool.exe'
$Subject = 'CN=ChaoswareHQ'
$Password = 'pzcore'
$Assets = @('StoreLogo.png', 'Square44x44Logo.png', 'Square150x150Logo.png', 'Wide310x150Logo.png')

function Write-Step([string]$Message) {
    Write-Host ""
    Write-Host "== $Message" -ForegroundColor Cyan
}

function Write-Ok([string]$Message) {
    Write-Host "   ok    $Message" -ForegroundColor Green
}

foreach ($Tool in @($MakeAppx, $SignTool)) {
    if (-not (Test-Path -LiteralPath $Tool)) {
        throw "Missing Windows SDK tool: $Tool"
    }
}
foreach ($Name in $Assets) {
    if (-not (Test-Path -LiteralPath (Join-Path $Logos $Name))) {
        throw "Missing logo: $(Join-Path $Logos $Name). Resize the source into assets\logo first."
    }
}

Write-Step 'Compiling Windows resources'
$Rc = Join-Path $Sdk 'rc.exe'
if (-not (Test-Path -LiteralPath $Rc)) {
    throw "Missing Windows SDK tool: $Rc"
}
$RcFile = Join-Path $Root 'assets\windows.rc'
$Resource = Join-Path $Work 'pzcore.res'
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$Includes = @(
    'C:\Program Files (x86)\Windows Kits\10\Include\10.0.26100.0\um',
    'C:\Program Files (x86)\Windows Kits\10\Include\10.0.26100.0\shared'
) | Where-Object { Test-Path -LiteralPath $_ }
$RcArgs = @('/nologo', '/fo', $Resource) + ($Includes | ForEach-Object { '/I'; $_ }) + @($RcFile)
& $Rc @RcArgs
if ($LASTEXITCODE -ne 0) { throw 'rc failed.' }
Write-Ok $Resource

Write-Step 'Building PzCore.exe'
$PreviousFlags = $env:RUSTFLAGS
$env:RUSTFLAGS = (@($PreviousFlags, "-C link-arg=$Resource") | Where-Object { $_ }) -join ' '
Push-Location $Root
try {
    & cargo build --release -p pzcore
    if ($LASTEXITCODE -ne 0) { throw 'cargo build failed.' }
} finally {
    Pop-Location
    $env:RUSTFLAGS = $PreviousFlags
}
$Exe = Join-Path $Root 'target\release\PzCore.exe'
if (-not (Test-Path -LiteralPath $Exe)) {
    throw "Executable not found: $Exe"
}

Write-Step 'Staging the package'
if (Test-Path -LiteralPath $Stage) {
    Remove-Item -LiteralPath $Stage -Recurse -Force
}
New-Item -ItemType Directory -Force -Path (Join-Path $Stage 'logo') | Out-Null
Copy-Item -LiteralPath $Exe -Destination (Join-Path $Stage 'PzCore.exe')
Copy-Item -LiteralPath $Manifest -Destination (Join-Path $Stage 'AppxManifest.xml')
foreach ($Name in $Assets) {
    Copy-Item -LiteralPath (Join-Path $Logos $Name) -Destination (Join-Path $Stage 'logo' $Name)
}
Write-Ok $Stage

Write-Step 'Packing the MSIX'
New-Item -ItemType Directory -Force -Path $Work | Out-Null
& $MakeAppx pack /o /d $Stage /p $Output
if ($LASTEXITCODE -ne 0) { throw 'makeappx failed.' }
Write-Ok $Output

Write-Step 'Signing'
if (-not $Certificate) {
    $Certificate = Join-Path $Work 'PzCore-dev.pfx'
}
if (-not (Test-Path -LiteralPath $Certificate)) {
    $Cert = New-SelfSignedCertificate `
        -Type Custom `
        -Subject $Subject `
        -KeyUsage DigitalSignature `
        -KeyExportPolicy Exportable `
        -FriendlyName 'PzCore MSIX dev' `
        -CertStoreLocation Cert:\CurrentUser\My `
        -NotAfter (Get-Date).AddYears(5) `
        -TextExtension @('2.5.29.37={text}1.3.6.1.5.5.7.3.3', '2.5.29.19={text}')
    $Secure = ConvertTo-SecureString -String $Password -Force -AsPlainText
    Export-PfxCertificate -Cert $Cert -FilePath $Certificate -Password $Secure | Out-Null
    $Cer = [System.IO.Path]::ChangeExtension($Certificate, '.cer')
    Export-Certificate -Cert $Cert -FilePath $Cer | Out-Null
    Import-Certificate -FilePath $Cer -CertStoreLocation Cert:\CurrentUser\TrustedPeople | Out-Null
    Write-Ok "created $Certificate"
}
& $SignTool sign /fd SHA256 /a /f $Certificate /p $Password $Output
if ($LASTEXITCODE -ne 0) { throw 'signtool failed.' }
Write-Ok 'signed'

if ($Bundle) {
    Write-Step 'Bundling'
    $BundleDir = Join-Path $Work 'bundle'
    New-Item -ItemType Directory -Force -Path $BundleDir | Out-Null
    Copy-Item -LiteralPath $Output -Destination $BundleDir -Force
    & $MakeAppx bundle /o /d $BundleDir /p $BundleOutput
    if ($LASTEXITCODE -ne 0) { throw 'makeappx bundle failed.' }
    Write-Ok $BundleOutput
}

if ($Install) {
    Write-Step 'Installing'
    Add-AppxPackage -Path $Output -ForceUpdateFromAnyVersion
    Write-Ok 'installed'
}

Write-Host ""
Write-Host "MSIX: $Output" -ForegroundColor Green
if (-not $Install) {
    Write-Host "Install with: .\tools\package-msix.ps1 -Install (certificate must be trusted machine-wide)"
}
