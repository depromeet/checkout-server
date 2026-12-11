package com.depromeet.checkout.infra.storage.postgresql

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SchemaTest : StorageTest() {
    @Test
    fun `Flyway 가 모든 마이그레이션을 적용하고 엔티티가 스키마와 맞는다`() {
        val applied = jdbcTemplate.queryForObject(
            "select count(*) from flyway_schema_history where success",
            Int::class.java,
        )

        assertEquals(12, applied)
    }

    @Test
    fun `집계 제외 회원 목록 테이블이 analytics 스키마에 있다`() {
        val columns = jdbcTemplate.queryForList(
            """
            select column_name || ':' || data_type || ':' || is_nullable
            from information_schema.columns
            where table_schema = 'analytics' and table_name = 'excluded_member'
            order by ordinal_position
            """.trimIndent(),
            String::class.java,
        )

        assertEquals(
            listOf(
                "member_id:bigint:NO",
                "note:character varying:YES",
                "created_at:timestamp with time zone:NO",
            ),
            columns,
        )
    }
}
