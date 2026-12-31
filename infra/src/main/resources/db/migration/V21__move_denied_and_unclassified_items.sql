-- 이미 저장된 저장물을 새 기준으로 옮긴다. 새 저장물에 같은 기준을 쓰는 앱과 함께 배포한다.
--   원문 접근 제한으로 정리에 실패한 것 → 정리 완료, 링크만 저장된 자료
--   정리가 끝났는데 카테고리가 없는 것 → 기타
-- 채운 기타는 자동으로 정한 것(AI)이라 메모로 분류할 수 있다. 있던 카테고리와 메모는 바꾸지 않는다.
-- 덮어쓰면 원래 상태를 알 수 없어 옛 값을 따로 남긴다. 문제가 없으면 이 표는 나중에 지운다. 앱은 읽지도 쓰지도 않는다.

create table saved_item_move_backup (
    saved_item_id   bigint      primary key,
    process_status  varchar(20) not null,
    fail_code       varchar(30),
    category        varchar(30),
    category_source varchar(10),
    collect_level   varchar(20) not null,
    version         bigint      not null,
    moved_at        timestamptz not null
);

-- 행을 잠가, 옛 값을 남긴 뒤 옮기기 전에 앱이 바꾸지 못하게 한다.
insert into saved_item_move_backup
    (saved_item_id, process_status, fail_code, category, category_source, collect_level, version, moved_at)
select id, process_status, fail_code, category, category_source, collect_level, version, now()
from saved_item
where deleted_at is null
  and ((process_status = 'FAILED' and fail_code = 'ACCESS_DENIED') or (process_status = 'DONE' and category is null))
for update;

-- 상세의 "링크만"은 정리 완료이고 수집 수준이 LINK_MEMO 인 것이라, 접근 제한이던 것은 수집 수준도 바꾼다.
-- version 을 올려, 옮기기 전에 읽은 작업이 옛 값으로 덮지 못하게 한다.
update saved_item s
set process_status = 'DONE',
    fail_code = null,
    collect_level = case when b.process_status = 'FAILED' then 'LINK_MEMO' else s.collect_level end,
    category = coalesce(s.category, 'ETC'),
    category_source = coalesce(s.category_source, 'AI'),
    version = s.version + 1,
    updated_at = now()
from saved_item_move_backup b
where s.id = b.saved_item_id;
