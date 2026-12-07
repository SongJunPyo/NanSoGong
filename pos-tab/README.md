# 난소공 토스 POS 탭 화면

토스 POS 의 **"난소공" 탭**에 난소공 웹앱을 그대로 띄우는 탭 화면(iframe) 플러그인입니다 (토스 공식 템플릿 `iframe-plugin-ts` 의 구조).
쿠폰 적용은 화면 없이 도는 워커 플러그인 [pos-plugin](../pos-plugin/README.md) 이 따로 합니다. 토스는 플러그인마다 실행 환경(웹 워커 · 탭 화면)을 하나만 고르므로 둘을 따로 등록합니다.

## 하는 일

- 탭을 열면 `NSG_WEB_URL` 의 웹앱을 탭 전체에 띄웁니다. 웹앱의 화면 · 기능을 그대로 씁니다
- 웹앱이 뜨면 보내는 준비 신호(`postMessage`, 출처가 `NSG_WEB_URL` 인 것만)를 받아야 안내 화면을 숨깁니다. 20초 안에 신호가 없으면 **다시 열기** 버튼을 보여 줍니다
  - iframe 의 `load` 는 인터넷이 끊겨 브라우저 오류 화면이 떠도 나므로 쓰지 않습니다
- 탭 이름 · 설명은 `public/iframe-manifest.json` 의 `tab.title` · `tab.description` 입니다

## 알아 둘 것

- **탭 안에서는 로그인이 약 30분 뒤 풀립니다.** 탭 안의 웹앱은 POS 기준으로 다른 사이트라서 Refresh 쿠키(`SameSite=Lax`)가 저장 · 전송되지 않습니다. 그래서 Access 토큰이 만료되면(`access-token-ttl: 30m`) `/auth/refresh` 가 실패하고 로그인 화면으로 갑니다. 탭을 열 때도 다시 로그인(또는 간편 로그인)합니다
  - 쇼핑몰 연결 · 쇼핑몰에서 품목 찾기처럼 바깥 화면에 다녀오는 기능은 돌아올 때 앱이 새로 떠서 로그인이 풀립니다
  - 쿠키를 `SameSite=None` 으로 풀어 해결하려면 응답에 `frame-ancestors` 로 POS 출처만 허용해야 합니다 (결정 필요)
- 웹앱 응답에 `X-Frame-Options` · `frame-ancestors` 를 걸면 탭에 뜨지 않습니다

## 준비

```bash
cp .env.example .env      # NSG_WEB_URL 채우기 (커밋 금지). 비어 있으면 빌드가 멈춘다
npm install
```

- `NSG_WEB_URL`: 띄울 웹앱 https 주소. 토스 개발자센터 이 플러그인의 **ACL(허용 주소)** 에도 넣습니다

## 빌드 · 배포

```bash
npm run dev         # 브라우저에서 미리 보기
npm run package     # 타입 검사 + 빌드 → nansogong-pos-tab.zip (안에 dist/index.html · dist/iframe-manifest.json)
```

1. 토스 개발자센터에 플러그인을 하나 더 만들고 실행 환경을 **탭 화면**으로, ACL 에 `NSG_WEB_URL` 을 넣습니다
2. **개발용 파일 추가**로 zip 을 올리고 **배포** → 테스트 단말기에서 POS 를 다시 시작합니다
3. POS 왼쪽 위 메뉴 > 기타 > 외부 서비스 쪽에서 **난소공** 탭을 엽니다
