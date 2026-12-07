# 난소공 앱 (Android · iOS)

사장님 화면(`frontend/` PWA)을 Android · iOS 앱으로 감싼 것입니다 ([Capacitor](https://capacitorjs.com) 8).
화면 코드는 앱에 넣지 않고, 앱이 `https://nansogong.today` 를 엽니다. 화면을 배포하면 앱도 바로 바뀝니다 (APK 를 다시 만들 필요 없음).

| 파일 | 하는 일 |
|---|---|
| `capacitor.config.json` | 앱 ID `today.nansogong.app` · 이름 · 여는 주소(`server.url`). iOS 는 `ios.contentInset: always` 로 화면을 안전 영역 안쪽에 둔다 |
| `www/offline.html` | 서버에 닿지 못할 때 보이는 화면 (다시 시도 버튼) |
| `android/app/src/main/java/.../MainActivity.java` | 화면을 상태바 · 내비게이션 바 · 키보드 안쪽에 두고, 시스템 뒤로가기로 웹뷰 이전 화면에 돌아간다 |
| `assets/icon-master.png` | Android · iOS · PWA 아이콘의 벌 캐릭터 원본 |
| `android/app/src/main/res/` | Android 벌 캐릭터 아이콘 · 스플래시 |
| `ios/App/App/Assets.xcassets/` | iOS 벌 캐릭터 아이콘(1024px) · 스플래시 PNG |

## 준비 (처음 한 번)

- Node 22 · JDK 21
- Android SDK: Android Studio 를 설치하거나, 명령줄 도구로 `platform-tools` · `platforms;android-36` · `build-tools;36.0.0` 설치
- `android/local.properties` 에 `sdk.dir=C:/Users/<나>/AppData/Local/Android/Sdk` (커밋 금지. Android Studio 로 열면 자동으로 만든다)

```bash
cd mobile
npm ci
npx cap sync             # capacitor.config.json · www/ 를 android/ · ios/ 에 반영
```

## APK 만들기

```bash
cd mobile/android
./gradlew assembleDebug     # 시험용 → app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # 배포용 → app/build/outputs/apk/release/app-release.apk
```

배포용은 서명이 필요합니다. `android/keystore.properties` (커밋 금지) 에 키 위치를 적습니다. 없으면 서명 없는 APK 가 나와 설치되지 않습니다.

```properties
storeFile=C:/Users/<나>/.nansogong/nansogong-release.jks
storePassword=...
keyAlias=nansogong
keyPassword=...
```

- 🚨 키 파일(`.jks`)과 비밀번호는 저장소 · 이슈 · 메신저에 올리지 않는다. 잃어버리면 이미 설치한 앱을 같은 앱으로 업데이트할 수 없다 (지우고 다시 설치)
- 새 APK 를 배포할 때는 `android/app/build.gradle` 의 `versionCode` 를 1 올리고 `versionName` 을 바꾼다
- 릴리스에 올리기 전에 `app-release.apk` 이름을 `NanSoGong-android-<versionName>.apk` 로 바꾼다 (예: `NanSoGong-android-1.1.apk`)

## 설치 (직접 배포)

- Android 1.1 APK는 GitHub Releases의 `android-v1.1` 릴리스에서 `NanSoGong-android-1.1.apk`를 받습니다. 게시 전에는 릴리스가 보이지 않습니다.
- 게시된 APK의 SHA-256은 `F848012BEC6D62613E5ABEE232BDF8757F1097101384338F9F81AFEFBC029553`입니다. PC에서 `Get-FileHash NanSoGong-android-1.1.apk -Algorithm SHA256`으로 비교합니다.
- Android SDK가 설치된 Windows PC에서는 `powershell -File mobile/scripts/verify-release-apk.ps1 -ApkPath NanSoGong-android-1.1.apk -ExpectedHash <위 SHA-256>`로 해시·v2 서명·배포 서명 인증서·앱 ID·버전을 함께 확인합니다. 앱 ID와 버전은 지금 받아 둔 코드의 `android/app/build.gradle` 값과 비교하므로, 현재 `build.gradle` 버전의 APK만 확인됩니다(버전을 올린 뒤에는 이전 APK가 버전 불일치로 실패합니다). 스크립트는 Windows 전용입니다(`apksigner.bat`, `aapt.exe` 사용).
- 휴대폰으로 APK를 받아 열면 "출처를 알 수 없는 앱" 허용을 묻습니다. 허용하고 설치합니다. 기존 1.0 앱은 삭제하지 않고 같은 APK를 열어 업데이트합니다.
- PC에 USB로 연결했다면 `adb install -r NanSoGong-android-1.1.apk`로 설치·업데이트할 수 있습니다. 1.0과 1.1은 같은 배포 서명 인증서로 서명되어 있어 삭제 없이 업데이트됩니다. 인증서 SHA-256은 검증 스크립트가 확인합니다. 업데이트가 실패하면 기존 앱을 삭제하기 전에 릴리스 담당자에게 확인합니다.

## iOS (Mac 필요)

iOS 앱은 Mac 의 Xcode 로만 빌드 · 설치할 수 있다. Windows 에서는 `ios/` 프로젝트를 고치고 `npx cap sync` 까지만 된다.

1. Mac 에 Xcode · Node 22 설치 → 저장소를 받고 `cd mobile && npm ci && npx cap sync ios`
2. `npx cap open ios` → Xcode 에서 `App` 대상 > **Signing & Capabilities** > Team 에 Apple ID 선택
   - 무료 Apple ID: 아이폰을 Mac 에 USB 로 연결해 바로 설치. **7일 뒤 앱이 열리지 않으면** 다시 설치한다. 아이폰 **설정 > 개인정보 보호 및 보안 > 개발자 모드** 를 켜고, **설정 > 일반 > VPN 및 기기 관리** 에서 개발자를 신뢰한다
   - Bundle ID `today.nansogong.app` 이 이미 쓰인다고 나오면 Xcode 에서만 다른 이름(예: `today.nansogong.app.<이름>`)으로 바꿔 설치한다 (커밋하지 않는다)
   - 여러 사람에게 배포하려면 Apple Developer Program(유료) + TestFlight
3. 위쪽 기기 선택에서 연결한 아이폰을 고르고 ▶ 실행

## 서버 주소를 바꿀 때

`capacitor.config.json` 의 `server.url` 과 `www/` 두 파일의 주소를 함께 바꾸고 `npx cap sync` → APK · iOS 앱을 다시 만듭니다.
http 주소(예: dev 고정 IP)는 Android 가 막으므로 쓰지 않습니다.
