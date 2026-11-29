"""재고 운영 기준 · 발주 추천 설정값 (Spring 으로 옮기면 app.replenishment.* 설정이 된다)"""

REVIEW_DAYS = 7          # R: 검토 주기 (며칠마다 발주를 다시 보나). 목표 확보 수량 = (L + R)일 치
# 발주 검토 기준이 L일에 더해 며칠을 더 버티게 하나
#   0 = 요청 공식 (검토 기준 = L일 치). 점검과 점검 사이에 재고가 기준 아래로 떨어지면 대비가 없어 품절이 잦다
#   1 = 매일 점검할 때 보완 공식 (검토 기준 = L + 1일 치). 시뮬레이션: 품절 190 → 11 품목·일, 발주 금액 +3.6% (README)
#   팀이 정하기 전까지 요청 공식(0)으로 둔다
REORDER_EXTRA_DAYS = 0
FORECAST_DAYS = 14       # 예측을 받아 오는 날 수 (수요 예측 모델이 낼 수 있는 최대)
LOOKBACK_DAYS = 90       # 옵션 선택 비율 · 주문 유형(매장/포장·배달) 비율을 구하는 과거 기간
BASELINE_DAYS = 28       # 비교용 '최근 4주 평균 소모량' 기간
Z_90 = 1.2816            # 정규분포에서 위쪽 10% 경계 = 평균 + 1.2816 × 표준편차 (비교용 4주 평균의 상한을 만들 때)
CLOSED_LINE_STATUSES = ("RECEIVED", "REJECTED", "CLOSED_REMAINING")  # 이 줄은 더 올 수량이 없다
FINISHED_PO_STATUSES = ("RECEIVED", "CLOSED", "CANCELED")            # 끝난 발주
