-- 수요 예측 모델은 날씨를 입력으로 쓰지 않는다 (docs/rules/ai.md 수요 예측) → drivers 설명에서 날씨 요약을 뺀다. 칸 · 데이터는 그대로
COMMENT ON COLUMN demand_forecast.drivers IS '주요 영향 요인과 예측에 쓴 일정 ID 사본. 화면 근거 표시용. 예: {"factors":{"방학":-0.15},"scheduleIds":[12]}';
