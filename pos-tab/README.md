# 난소공 토스 POS 탭 화면

토스 POS 의 **"난소공" 탭**에 난소공 웹앱을 그대로 띄우는 탭 화면(iframe) 플러그인입니다 (토스 공식 템플릿 `iframe-plugin-ts` 의 구조).
쿠폰 적용은 화면 없이 도는 워커 플러그인 [pos-plugin](../pos-plugin/README.md) 이 따로 합니다. 토스는 플러그인마다 실행 환경(웹 워커 · 탭 화면)을 하나만 고르므로 둘을 따로 등록합니다.

## 하는 일

- 탭을 열면 `NSG_WEB_URL` 의 웹앱을 탭 전체에 띄웁니다. 웹앱의 화면 · 기능을 그대로 씁니다
- 20초 안에 뜨지 않으면 **다시 열기** 버튼을 보여 줍니다
- 탭 이름 · 설명은 `public/iframe-manifest.json` 의 `tab.title` · `tab.description` 입니다

## 알아 둘 것

- 탭 안의 웹앱은 POS 기준으로 다른 사이트라서, 운영의 로그인 쿠키(`SameSite=Lax`)가 가지 않아 **자동 로그인이 되지 않을 수 있습니다**. 탭을 열 때 로그인(또는 간편 로그인)합니다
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
