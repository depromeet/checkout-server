-- 링크나 이미지를 여러 개 한 번에 담은 기록(spec be/api-import.md I-7). 진행 상황과 완료 배너를 여기서 읽는다.
create table import_batch (
    id              bigint generated always as identity primary key,
    member_id       bigint      not null,
    -- 웹이 만든 요청 번호. 응답을 받지 못해 다시 보내도 두 번 담지 않는다.
    request_id      uuid        not null,
    item_type       varchar(20) not null,
    total_count     int         not null,
    duplicate_count int         not null,
    created_at      timestamptz not null,
    finished_at     timestamptz,
    confirmed_at    timestamptz
);

create unique index uk_import_batch_member_request on import_batch (member_id, request_id);
-- 앞서 담은 것의 정리가 끝나야 또 담을 수 있다. 동시에 와도 하나만 받는다.
create unique index uk_import_batch_member_unfinished on import_batch (member_id) where finished_at is null;

-- 어느 때 한 번에 담은 것인지. 하나씩 담았으면 null 이다.
alter table saved_item add column import_batch_id bigint;

-- started_at 은 5분을 세기 시작한 시각이고, null 이면 아직 시작하지 않은 것이다.
-- group_id 는 차례를 기다렸다가 함께 처리하는 작업들의 번호이고, 바로 처리하는 작업은 null 이다.
alter table processing_job
    add column started_at timestamptz,
    add column group_id   bigint;
