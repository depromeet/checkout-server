-- 메모를 마지막으로 쓰거나 고친 시각. 지울 때는 바꾸지 않는다.
-- 재분류는 마지막 분류 뒤에 메모를 쓰거나 고친 저장물만 받는다(PRD PROCESS-02). 처리 작업으로는 메모를 고친 시각을 알 수 없어 둔다.
-- 이미 있는 행은 null(마지막 분류 뒤에 쓰지 않음)이다.
alter table saved_item add column memo_written_at timestamptz;
