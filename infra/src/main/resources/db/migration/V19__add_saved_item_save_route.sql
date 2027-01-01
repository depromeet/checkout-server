-- 어떻게 담았는지(직접 · 앱 공유 시트 · 한 번에 가져오기). 지금까지 운영에는 직접 담기만 있어 기존 행은 DIRECT 다.
-- import_source 는 한 번에 가져올 때 고른 곳이고, 그 밖에는 null 이다.
alter table saved_item
    add column save_route varchar(20) not null default 'DIRECT',
    add column import_source varchar(30);
