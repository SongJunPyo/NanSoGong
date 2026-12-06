# 난소공 Android 앱

사장님 화면(`frontend/` PWA)을 Android 앱으로 감싼 것입니다 ([Capacitor](https://capacitorjs.com) 8).
화면 코드는 앱에 넣지 않고, 앱이 `https://nansogong.today` 를 엽니다. 화면을 배포하면 앱도 바로 바뀝니다 (APK 를 다시 만들 필요 없음).

| 파일 | 하는 일 |
|---|---|
| `capacitor.config.json` | 앱 ID `today.nansogong.app` · 이름 · 여는 주소(`server.url`) |
| `www/offline.html` | 서버에 닿지 못할 때 보이는 화면 (다시 시도 버튼) |
| `android/app/src/main/java/.../MainActivity.java` | 화면을 상태바 · 내비게이션 바 · 키보드 안쪽에 둔다 (화면은 `env(safe-area-inset-*)` 만 씀) |
| `android/app/src/main/res/` | 아이콘 · 스플래시 (화면 로고와 같은 커피잔 벡터) |

## 준비 (처음 한 번)

- Node 22 · JDK 21
- Android SDK: Android Studio 를 설치하거나, 명령줄 도구로 `platform-tools` · `platforms;android-36` · `build-tools;36.0.0` 설치
- `android/local.properties` 에 `sdk.dir=C:/Users/<나>/AppData/Local/Android/Sdk` (커밋 금지. Android Studio 로 열면 자동으로 만든다)

```bash
cd mobile
npm ci
npx cap sync android     # capacitor.config.json · www/ 를 android/ 에 반영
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

## 설치 (직접 배포)

- 휴대폰으로 `app-release.apk` 를 받아 열면 "출처를 알 수 없는 앱" 허용을 묻습니다. 허용하고 설치합니다
- PC 에 USB 로 연결했다면: `adb install -r app-release.apk`

## 서버 주소를 바꿀 때

`capacitor.config.json` 의 `server.url` 과 `www/` 두 파일의 주소를 함께 바꾸고 `npx cap sync android` → APK 를 다시 만듭니다.
http 주소(예: dev 고정 IP)는 Android 가 막으므로 쓰지 않습니다.
