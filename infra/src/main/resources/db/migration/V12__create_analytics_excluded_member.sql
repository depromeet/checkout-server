-- 지표 집계에서 뺄 팀원·테스트 계정 목록(docs/metrics.md 4절). 운영에서 사람이 넣고, 앱 코드는 읽지도 쓰지도 않는다.

create table analytics.excluded_member (
    member_id  bigint primary key,
    note       varchar(50),
    created_at timestamptz not null default now()
);
