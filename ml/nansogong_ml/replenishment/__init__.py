"""수요 예측 → 재료 소모량 → 재고 운영 기준(UF-09) → 추천 발주 수량(UF-12) 미리보기

🚨 계산 방식을 확인하는 미리보기용이다. 팀 규칙상 발주 필요량은 Spring 이 계산한다 (docs/rules/domain.md 발주 · 구매).
   옮길 때 볼 공식 정리: README.md (이 폴더)
   DB 는 읽기만 한다. item.reorder_point · target_qty · policy_basis, purchase_order 에 쓰지 않는다.
"""
