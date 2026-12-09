-- 이미 레시피 저장 · 메뉴 추가에 쓴 메뉴 제안(MENU)을 확인 완료(ACKNOWLEDGED)로 바꾼다.
--   지금 코드는 쓸 때 바로 바꾸지만(AgentSuggestionService.linkSaved), 그 전에 쓴 제안은 검토 대기로 남아
--   홈 · 제안 전체보기 · 알림에 계속 보인다. 결정 전 상태만 바꾸고 대체 · 만료된 옛 버전은 그대로 둔다
UPDATE suggestion s
SET status = 'ACKNOWLEDGED', updated_at = now()
WHERE s.suggestion_type = 'MENU'
  AND s.status IN ('PENDING', 'ON_HOLD', 'NEEDS_FIX')
  AND (s.added_menu_id IS NOT NULL                                                    -- 신메뉴 추천으로 메뉴를 추가함
       OR EXISTS (SELECT 1 FROM recipe_item ri WHERE ri.suggestion_id = s.suggestion_id)        -- 레시피 줄에 연결됨
       OR EXISTS (SELECT 1 FROM recipe_version rv WHERE rv.suggestion_id = s.suggestion_id));   -- 빈 옵션 저장은 버전에만 남는다
