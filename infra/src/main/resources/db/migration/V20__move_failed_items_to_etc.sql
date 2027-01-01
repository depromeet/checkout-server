-- 이미 정리에 실패해 있고 카테고리가 없는 저장물을 AI 가 고른 기타로 옮긴다(PRD PROCESS-02).
-- 컬렉션은 카테고리가 있는 정리 실패만 보여 준다. 새로 실패하는 저장물은 앱이 실패를 저장할 때 기타로 둔다.
-- 옮기기 전에는 모두 카테고리가 비어 있어 값을 따로 남기지 않는다.
update saved_item
set category = 'ETC', category_source = 'AI', version = version + 1, updated_at = now()
where process_status = 'FAILED' and category is null and deleted_at is null;
