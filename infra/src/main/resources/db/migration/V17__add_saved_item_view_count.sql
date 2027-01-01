-- 저장물마다 본 횟수. 상세를 연 것과 채팅에서 원문을 바로 연 것을 센다. 이전 기록이 저장물마다 남아 있지 않아 기존 저장물은 0부터 시작한다.
alter table saved_item
    add column view_count int not null default 0,
    add column last_viewed_at timestamptz; -- 마지막으로 센 시각
