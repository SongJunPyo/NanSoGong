# 난소공 토스 POS 플러그인 (#393)

사장님이 앱에서 승인한 쿠폰을 토스 POS 에서 적용하는 POS 플러그인입니다 (토스 공식 템플릿 `worker-plugin-ts` 기반).
서버와 주고받는 모양은 [contracts/pos-plugin](../contracts/pos-plugin/README.md) 에 있습니다.

## 하는 일

1. POS 가 켜지면 서버에서 쿠폰을 받아 갑니다. 이때 사장님 앱의 쿠폰이 **POS 반영 완료**가 됩니다
2. 장바구니가 바뀌면 지금 쓸 수 있는 쿠폰(요일 · 시간대 · 대상 메뉴 · 사용 한도)을 묻고, 있으면 알림에 **[쿠폰 적용]** 버튼을 띄웁니다
   - 여러 개면 플러그인 "사용하기" 화면에서 골라 적용할 수 있습니다
3. 직원이 누르면: 서버가 할인을 확정 → 장바구니 + 쿠폰 할인으로 **새 주문**을 만들고(`order.add`) 장바구니를 비움 → 서버에 사용 기록
4. 직원은 **주문 목록**에서 그 주문을 결제합니다

장바구니 줄에 할인을 붙이거나 결제 화면에서 할인을 더하는 방식은 결제 오류가 나거나 POS 화면에 반영되지 않아 쓰지 않습니다 (2026-12-03 테스트 가맹점 시험, #354).

## 준비

```bash
cp .env.example .env      # NSG_API_BASE_URL · NSG_PLUGIN_KEY 채우기 (커밋 금지)
npm install
```

- `NSG_API_BASE_URL`: POS 기기에서 닿는 백엔드 https 주소. 토스 개발자센터 플러그인 **ACL(허용 주소)** 에도 넣습니다
- `NSG_PLUGIN_KEY`: 서버 `POS_PLUGIN_KEY` 와 같은 값
- 매장 연결: 사장님 앱의 연동 관리에서 토스 POS(가맹점 ID)를 연결해 둬야 합니다. 연결 안 된 가맹점은 서버가 404 로 거절합니다

## 실행 · 배포

```bash
npm run typecheck   # 타입 검사
npm run sim         # Windows PC 시뮬레이터 (토스 PluginTester)
npm run package     # 빌드 → nansogong-pos-plugin.zip (토스 개발자센터에 올린다)
```

## 확인할 것

- POS 장바구니의 `item.id` 가 Open API 카탈로그 상품 ID(POS 메뉴 연결의 POS 메뉴 코드, #344)와 같은지 — 테스트 가맹점에서 처음 돌릴 때 확인
- 플러그인 `http.post` 에 객체를 넘기면 JSON 한 번으로 가는지 (서버는 두 모양 다 받는다)
- `setTimeout` 이 플러그인에서 돌지 않아(시험 때 확인) 정기 확인은 없습니다. POS 시작 · 장바구니 변경 때만 서버를 부릅니다
