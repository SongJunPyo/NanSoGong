# Windows 전용: Android SDK의 apksigner.bat, aapt.exe를 사용한다
param(
    [Parameter(Mandatory = $true)][string]$ApkPath,
    # 릴리스 페이지에 게시된 APK SHA-256
    [Parameter(Mandatory = $true)][string]$ExpectedHash,
    [string]$SdkPath
)

$ErrorActionPreference = 'Stop'
# 1.0부터 쓰는 배포 서명 인증서. 키가 바뀌면 기존 앱이 삭제 없이 업데이트되지 않는다
$releaseCertSha256 = '976f8ddff42537966d00bdd7638ad430987b8d7adcda23cb0c419903ecefaffd'

$apk = (Resolve-Path -LiteralPath $ApkPath).Path
$actualHash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
if ($actualHash -ne $ExpectedHash.Trim()) {
    throw "APK SHA-256 불일치: $actualHash"
}

# 앱 ID와 버전은 build.gradle 값과 비교해 릴리스마다 스크립트를 고치지 않게 한다
$gradle = Get-Content -LiteralPath (Join-Path $PSScriptRoot '..\android\app\build.gradle') -Raw
$appId = [regex]::Match($gradle, 'applicationId\s*=?\s*"([^"]+)"').Groups[1].Value
$versionCode = [regex]::Match($gradle, 'versionCode\s*=?\s*(\d+)').Groups[1].Value
$versionName = [regex]::Match($gradle, 'versionName\s*=?\s*"([^"]+)"').Groups[1].Value
if (-not $appId -or -not $versionCode -or -not $versionName) {
    throw 'build.gradle에서 applicationId, versionCode, versionName을 읽지 못했습니다.'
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
$signature = & $signer verify --verbose --print-certs $apk 2>&1
$signerExit = $LASTEXITCODE
# Select-Object -First 1을 aapt 파이프라인에 바로 붙이면 aapt가 중간에 끊겨 종료 코드가 -1이 될 수 있다
$badging = & $aapt dump badging $apk 2>&1
$aaptExit = $LASTEXITCODE
$ErrorActionPreference = 'Stop'

if ($signerExit -ne 0 -or -not ($signature -match 'Verified using v2 scheme \(APK Signature Scheme v2\): true')) {
    throw 'APK v2 서명 검증 실패'
}
$certs = @($signature | Select-String 'certificate SHA-256 digest: ([0-9a-fA-F]+)' | ForEach-Object { $_.Matches[0].Groups[1].Value.ToLower() })
if ($certs.Count -ne 1 -or $certs[0] -ne $releaseCertSha256) {
    throw "APK 서명 인증서가 배포 키와 다릅니다 (SHA-256 $($certs -join ', ')). 기존 앱이 업데이트되지 않습니다."
}
$expectedPackage = "name='$([regex]::Escape($appId))' versionCode='$versionCode' versionName='$([regex]::Escape($versionName))'"
$package = $badging | Select-String '^package:' | Select-Object -First 1
if ($aaptExit -ne 0 -or -not $package -or $package.Line -notmatch $expectedPackage) {
    throw "APK 앱 ID 또는 버전이 build.gradle($appId $versionName, versionCode $versionCode)과 다릅니다."
}

Write-Output "APK 검증 통과: $appId $versionName (versionCode $versionCode), v2 서명, 배포 인증서, SHA-256 $actualHash"
