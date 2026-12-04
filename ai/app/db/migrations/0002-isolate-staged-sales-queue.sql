-- 이전 워커의 선점 SQL(PENDING/RUNNING)에는 단계별 매출 작업이 보이지 않는다.
-- 외부 상태 이름은 JobRecord가 기존 PENDING/RUNNING으로 변환한다.
ALTER TABLE job DROP CONSTRAINT job_status_check;
ALTER TABLE job DROP CONSTRAINT job_check;
ALTER TABLE job DROP CONSTRAINT job_check1;
ALTER TABLE job ADD CONSTRAINT job_status_check CHECK (
  status IN ('PENDING', 'RUNNING', 'PENDING_SALES_V1', 'RUNNING_SALES_V1', 'SUCCEEDED', 'FAILED', 'CANCELED'));
ALTER TABLE job ADD CONSTRAINT job_active_finished_check CHECK (
  (status IN ('PENDING', 'RUNNING', 'PENDING_SALES_V1', 'RUNNING_SALES_V1')) = (finished_at IS NULL));
ALTER TABLE job ADD CONSTRAINT job_running_lease_check CHECK (
  status NOT IN ('RUNNING', 'RUNNING_SALES_V1') OR (lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL));
CREATE INDEX idx_job_staged_active ON job (created_at)
  WHERE status IN ('PENDING_SALES_V1', 'RUNNING_SALES_V1');

-- 이전 단계별 구현으로 접수한 미완료 작업도 같은 보호를 적용한다.
UPDATE job SET status = CASE WHEN status = 'PENDING' THEN 'PENDING_SALES_V1' ELSE 'RUNNING_SALES_V1' END
WHERE job_type = 'OPERATIONS_ANALYSIS' AND input->>'scope' = 'SALES'
  AND input->>'stage' IN ('DIAGNOSIS', 'ACTIONS') AND status IN ('PENDING', 'RUNNING');
