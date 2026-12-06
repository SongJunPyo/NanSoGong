param(
    [Parameter(Mandatory = $true)][string]$ApkPath,
    [string]$SdkPath
)

$ErrorActionPreference = 'Stop'
$apk = (Resolve-Path -LiteralPath $ApkPath).Path
$expectedHash = 'F848012BEC6D62613E5ABEE232BDF8757F1097101384338F9F81AFEFBC029553'
$actualHash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
if ($actualHash -ne $expectedHash) {
    throw "APK SHA-256 불일치: $actualHash"
}

if (-not $SdkPath) {
    $SdkPath = $env:ANDROID_HOME
}
if (-not $SdkPath) {
    $SdkPath = $env:ANDROID_SDK_ROOT
}
if (-not $SdkPath) {
    $properties = Join-Path $PSScriptRoot '..\android\local.properties'
    if (Test-Path -LiteralPath $properties) {
        $line = Get-Content -LiteralPath $properties | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
        if ($line) { $SdkPath = $line.Substring(8).Replace('\:', ':').Replace('\\', '\') }
    }
}
if (-not $SdkPath -or -not (Test-Path -LiteralPath $SdkPath)) {
    throw 'Android SDK 경로를 찾지 못했습니다. -SdkPath를 지정해 주세요.'
}

$buildTools = Get-ChildItem -LiteralPath (Join-Path $SdkPath 'build-tools') -Directory |
    Sort-Object { [version]($_.Name -replace '-.*$', '') } -Descending |
    Select-Object -First 1
if (-not $buildTools) { throw 'Android SDK build-tools가 없습니다.' }
$signer = Join-Path $buildTools.FullName 'apksigner.bat'
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
if (-not (Test-Path -LiteralPath $signer) -or -not (Test-Path -LiteralPath $aapt)) {
    throw 'apksigner.bat 또는 aapt.exe가 없습니다.'
}

# Windows PowerShell 5.1은 2>&1로 받은 stderr 경고를 오류로 바꿔 Stop에서 멈추므로 도구 실행 중에만 Continue로 둔다
$ErrorActionPreference = 'Continue'
$signature = & $signer verify --verbose $apk 2>&1
$signerExit = $LASTEXITCODE
# Select-Object -First 1을 aapt 파이프라인에 바로 붙이면 aapt가 중간에 끊겨 종료 코드가 -1이 될 수 있다
$badging = & $aapt dump badging $apk 2>&1
$aaptExit = $LASTEXITCODE
$ErrorActionPreference = 'Stop'

if ($signerExit -ne 0 -or -not ($signature -match 'Verified using v2 scheme \(APK Signature Scheme v2\): true')) {
    throw 'APK v2 서명 검증 실패'
}
$package = $badging | Select-String '^package:' | Select-Object -First 1
if ($aaptExit -ne 0 -or -not $package -or $package.Line -notmatch "name='today\.nansogong\.app' versionCode='2' versionName='1\.1'") {
    throw 'APK 앱 ID 또는 버전이 1.1 릴리스와 다릅니다.'
}

Write-Output "APK 검증 통과: today.nansogong.app 1.1 (versionCode 2), v2 서명, SHA-256 $actualHash"
