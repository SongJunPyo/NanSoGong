-- 2026-11-24~12-31 자금 캘린더 시연 보완. 전체 적재와 분리해 명시적으로 실행한다.
-- 미래 거래도 설명용 예시다. 실제 은행 수집·현재 잔액·운영 비용을 새로 기록하지 않는다.
SET TIME ZONE 'Asia/Seoul';

CREATE TEMP TABLE finance_demo_store ON COMMIT DROP AS
SELECT v.code,s.store_id,a.bank_account_id,i.integration_id
FROM (VALUES ('A','demo-office'),('B','demo-campus'),('C','demo-home')) v(code,login_id)
JOIN member m ON m.login_id=v.login_id
JOIN store s ON s.member_id=m.member_id
JOIN integration i ON i.store_id=s.store_id AND i.provider='OPEN_BANKING' AND i.external_store_id LIKE 'DEMO-FIN-%'
JOIN bank_account a ON a.store_id=s.store_id AND a.integration_id=i.integration_id AND a.is_primary=true;

DO $$ BEGIN
    IF (SELECT count(*) FROM finance_demo_store) <> 3
       OR (SELECT count(DISTINCT store_id) FROM finance_demo_store) <> 3
       OR (SELECT count(DISTINCT code) FROM finance_demo_store) <> 3 THEN
        RAISE EXCEPTION '세 시연 매장과 각 매장의 주 금융 계좌가 확인되어야 합니다';
    END IF;
END $$;
SELECT pg_advisory_xact_lock(139,hashtext(store_id::text)) FROM finance_demo_store ORDER BY store_id;

CREATE TEMP TABLE finance_demo_entry ON COMMIT DROP AS
SELECT d.store_id,d.bank_account_id,
       (p.expected_deposit_date + time '09:00')::timestamptz AS txn_at,'IN'::text AS direction,
       sum(p.expected_deposit_amount)::numeric(19,2) AS amount,
       '[시연] '||coalesce(p.card_company,'간편결제')||' 매출 정산 예시' AS description,
       'SETTLEMENT'::text AS category,
       'DEP:'||d.store_id||':'||p.expected_deposit_date||':'||coalesce(p.card_company,'간편결제') AS external_txn_id
FROM finance_demo_store d JOIN sales_payment p ON p.store_id=d.store_id
WHERE p.expected_deposit_date BETWEEN DATE '2026-11-24' AND DATE '2026-12-31'
  AND p.expected_deposit_amount>0
GROUP BY d.store_id,d.bank_account_id,p.expected_deposit_date,coalesce(p.card_company,'간편결제')
UNION ALL
SELECT d.store_id,d.bank_account_id,(x.day + time '10:00')::timestamptz,'OUT',x.amount,
       '[시연] '||x.label,x.category,x.category||':'||d.store_id||':'||date_trunc('month',x.day)::date
FROM finance_demo_store d
JOIN (VALUES
 ('A',DATE '2026-11-25','UTILITY',450000::numeric,'전기·수도·가스'),
 ('B',DATE '2026-11-25','UTILITY',380000,'전기·수도·가스'),
 ('C',DATE '2026-11-25','UTILITY',420000,'전기·수도·가스'),
 ('A',DATE '2026-12-01','FEE',33000,'POS 월 이용료'),
 ('B',DATE '2026-12-01','FEE',33000,'POS 월 이용료'),
 ('C',DATE '2026-12-01','FEE',33000,'POS 월 이용료'),
 ('A',DATE '2026-12-05','RENT',3500000,'건물 임대료'),
 ('B',DATE '2026-12-05','RENT',2500000,'건물 임대료'),
 ('C',DATE '2026-12-05','RENT',2800000,'건물 임대료'),
 ('A',DATE '2026-12-10','PAYROLL',6000000,'직원 급여'),
 ('B',DATE '2026-12-10','PAYROLL',5000000,'직원 급여'),
 ('C',DATE '2026-12-10','PAYROLL',4500000,'직원 급여'),
 ('A',DATE '2026-12-25','UTILITY',562500,'전기·수도·가스'),
 ('B',DATE '2026-12-25','UTILITY',475000,'전기·수도·가스'),
 ('C',DATE '2026-12-25','UTILITY',525000,'전기·수도·가스')
) x(code,day,category,amount,label) ON x.code=d.code;

-- 기존 정산 예정액이 없는 날짜는 임의 금액으로 채우지 않는다. 시연 원천부터 확인한다.
-- 생성 예정·기존 거래 모두 자금 캘린더 집계에 포함한 계좌만 날짜별 근거로 인정한다.
DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM finance_demo_store d CROSS JOIN generate_series(DATE '2026-11-24',DATE '2026-12-31',INTERVAL '1 day') day
        WHERE NOT EXISTS (SELECT 1 FROM finance_demo_entry e
                          JOIN bank_account a ON a.bank_account_id=e.bank_account_id AND a.store_id=e.store_id
                          WHERE e.store_id=d.store_id AND a.is_included AND e.txn_at::date=day::date)
          AND NOT EXISTS (SELECT 1 FROM bank_transaction t
                          JOIN bank_account a ON a.bank_account_id=t.bank_account_id AND a.store_id=t.store_id
                          WHERE t.store_id=d.store_id AND a.is_included AND t.txn_at::date=day::date)
    ) THEN RAISE EXCEPTION '기간 안에 정산·출금 근거가 없는 날짜가 있습니다'; END IF;
END $$;

INSERT INTO bank_transaction(store_id,bank_account_id,external_txn_id,txn_at,txn_time_precision,direction,amount,
        balance_after,description,category,category_source,received_at,created_at,updated_at)
SELECT store_id,bank_account_id,external_txn_id,txn_at,'TIME',direction,amount,
       NULL,description,category,'AUTO',now(),now(),now()
FROM finance_demo_entry
ON CONFLICT(bank_account_id,external_txn_id) DO NOTHING;

-- 시연 출처만 추가하고 실제 last_synced_at·계좌 잔액·POS 완료일·기존 비용은 변경하지 않는다.
UPDATE integration i
SET sync_state=jsonb_set(i.sync_state,'{financeData}','{"source":"DEMO","demoThrough":"2026-12-31"}'::jsonb),updated_at=now()
FROM finance_demo_store d WHERE i.integration_id=d.integration_id
  AND i.sync_state->'financeData' IS DISTINCT FROM '{"source":"DEMO","demoThrough":"2026-12-31"}'::jsonb;
