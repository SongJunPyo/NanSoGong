-- 월별 비용 입력 확인의 시연 데이터. 실제 사용자 확인 기록이 아니다.
-- office: 5개 분류 확인, campus: 월세·인건비만 확인, home: 모두 미확인(행 없음).
SET TIME ZONE 'Asia/Seoul';
INSERT INTO expense_confirmation(store_id, month, category, status, confirmed_by, confirmed_at)
SELECT s.store_id, date_trunc('month', current_date)::date, c.category,
       CASE WHEN EXISTS (
           SELECT 1 FROM expense e WHERE e.store_id=s.store_id AND e.category=c.category
             AND e.status='APPLIED' AND e.amount>0
             AND e.period_start <= (date_trunc('month', current_date)+interval '1 month - 1 day')::date
             AND e.period_end >= date_trunc('month', current_date)::date
       ) THEN 'CONFIRMED' ELSE 'NOT_APPLICABLE' END,
       m.member_id, now()
FROM member m JOIN store s ON s.member_id=m.member_id
CROSS JOIN (VALUES ('RENT'),('PAYROLL'),('FEE'),('UTILITY'),('OTHER')) AS c(category)
WHERE m.login_id='demo-office' OR (m.login_id='demo-campus' AND c.category IN ('RENT','PAYROLL'))
ON CONFLICT(store_id, month, category) DO UPDATE
SET status=EXCLUDED.status, confirmed_by=EXCLUDED.confirmed_by, confirmed_at=EXCLUDED.confirmed_at;
