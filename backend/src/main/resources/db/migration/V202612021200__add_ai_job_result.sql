-- ai_job.result: 제안을 만들지 않는 분석 작업(OPERATIONS_ANALYSIS)의 결과 (#247)
--   승인 대상이 아니라서 suggestion 에 넣지 않는다. 안의 모양은 scope 별 백엔드 DTO 로 고정하고 저장 전에 검증한다 (db.md 이름 · 타입 JSONB)
--   null 허용 칸 추가만 한다 → 롤링 배포 중 구버전 서버(ddl-auto: validate)와 함께 떠 있어도 문제없다
ALTER TABLE ai_job ADD COLUMN result JSONB;

COMMENT ON COLUMN ai_job.result IS '분석 작업 결과 (OPERATIONS_ANALYSIS). 키는 camelCase, 모양은 contracts/sales-analysis/. 제안 작업 · 끝나기 전이면 NULL';
