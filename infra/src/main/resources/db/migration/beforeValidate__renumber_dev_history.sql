-- develop 에만 둔다. main 에 넣지 않는다.
-- 개발 DB 에는 마이그레이션이 main 과 다른 번호로 먼저 적용돼 있다. 파일을 main 의 번호로 바꾸면 이력과 어긋나 앱이 뜨지 않으므로,
-- Flyway 가 이력을 검사하기 전에 이력의 번호와 파일 이름만 바꾼다. 내용은 같아 체크섬은 그대로다.
-- 옛 파일 이름일 때만 바꿔 여러 번 실행해도 결과가 같다. 새 DB 에는 이력 표가 없어 건너뛴다.
do $$
begin
    if to_regclass('public.flyway_schema_history') is null then
        return;
    end if;

    update public.flyway_schema_history h
    set version = n.version, script = n.new_script
    from (values
        ('V20__add_saved_item_view_count.sql', '17', 'V17__add_saved_item_view_count.sql'),
        ('V17__move_failed_items_to_etc.sql', '20', 'V20__move_failed_items_to_etc.sql')
    ) as n (old_script, version, new_script)
    where h.script = n.old_script;
end
$$;
