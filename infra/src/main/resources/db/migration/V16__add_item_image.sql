-- 올린 이미지(I-10). 담기(I-11) 전에는 저장물이 없어 따로 둔다. id 가 API 의 imageId 다.
create table item_image (
    id           uuid         primary key,
    member_id    bigint       not null,
    image_key    varchar(100) not null, -- S3 파일 이름(ImageKey). 여는 주소는 조회할 때마다 만든다
    content_hash varchar(64)  not null, -- 같은 이미지 확인용 SHA-256
    created_at   timestamptz  not null
);

-- 회원이 올린 같은 이미지 찾기
create index idx_item_image_member_hash on item_image (member_id, content_hash);

-- 이미지 저장물은 image_id 가 있고 링크 주소가 없다. 링크 저장물은 지금 그대로다.
alter table saved_item
    add column image_id uuid,
    alter column original_url drop not null,
    alter column normalized_url drop not null,
    alter column normalized_url_hash drop not null,
    add constraint ck_saved_item_link_or_image check (
        num_nonnulls(original_url, normalized_url, normalized_url_hash) = case when image_id is null then 3 else 0 end
    );

-- 이미지 하나는 저장물 하나에만 쓴다.
create unique index uk_saved_item_image on saved_item (image_id);
