-- 00_reset.sql보다 먼저 실행한다. 해당 스크립트는 FK 트리거를 꺼서 CASCADE도 실행하지 않는다.
-- 데모 회원의 확인 상태만 지우며 다른 매장의 비용·확인은 보존한다.
DELETE FROM expense_confirmation c
USING store s, member m
WHERE c.store_id = s.store_id AND s.member_id = m.member_id
  AND m.login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5', 'demo-campus', 'demo-home');
