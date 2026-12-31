package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.assertEquals

/**
 * 이미 저장된 원문 접근 제한 · 미분류 저장물을 새 기준으로 옮기고 옛 값을 남기는 V21.
 * 옛 스키마에 옛 값을 넣은 뒤 적용해야 해서, 같은 컨테이너에 데이터베이스를 따로 만들어 쓴다.
 */
class OldItemStatusMigrationTest : StorageTest() {
    @Autowired
    private lateinit var container: PostgreSQLContainer

    private lateinit var old: JdbcTemplate
    private var sequence = 0

    @BeforeEach
    fun createDatabase() {
        jdbcTemplate.execute("create database $DATABASE")
        val url = container.jdbcUrl.replace("/${container.databaseName}", "/$DATABASE")
        old = JdbcTemplate(DriverManagerDataSource(url, container.username, container.password))
        // V21 바로 앞까지. `?` 는 V20 이 없으면 있는 데까지만 적용한다.
        migrate("20?")
    }

    @AfterEach
    fun dropDatabase() {
        jdbcTemplate.execute("drop database $DATABASE with (force)")
    }

    @Test
    fun `원문 접근 제한 저장물을 링크만 저장된 정리 완료와 자동으로 정한 기타로 옮긴다`() {
        val id = insert(DENIED)

        migrate("21")

        assertEquals(Row("DONE", null, "ETC", "AI", "LINK_MEMO", 4), read(id))
    }

    @Test
    fun `정리가 끝난 미분류 저장물은 수집 수준을 그대로 두고 자동으로 정한 기타로 옮긴다`() {
        val id = insert(UNCLASSIFIED)

        migrate("21")

        assertEquals(Row("DONE", null, "ETC", "AI", "AUTO", 4), read(id))
    }

    @Test
    fun `먼저 기타가 된 원문 접근 제한 저장물도 옮긴다`() {
        val id = insert(DENIED.copy(category = "ETC", source = "AI"))

        migrate("21")

        assertEquals(Row("DONE", null, "ETC", "AI", "LINK_MEMO", 4), read(id))
    }

    @Test
    fun `원문 접근 제한 저장물에 있던 카테고리는 직접 고른 것도 메모로 분류한 것도 그대로 둔다`() {
        val chosen = insert(DENIED.copy(category = "ETC", source = "USER"))
        val classified = insert(DENIED.copy(category = "PLACE", source = "AI"))

        migrate("21")

        assertEquals(Row("DONE", null, "ETC", "USER", "LINK_MEMO", 4), read(chosen))
        assertEquals(Row("DONE", null, "PLACE", "AI", "LINK_MEMO", 4), read(classified))
    }

    @Test
    fun `메모와 메모를 쓴 시각은 바꾸지 않는다`() {
        val ids = listOf(insert(DENIED), insert(UNCLASSIFIED))
        val before = ids.map { memo(it) }

        migrate("21")

        assertEquals(before, ids.map { memo(it) })
    }

    @Test
    fun `대상이 아닌 저장물과 지운 저장물은 그대로 두고 백업에도 넣지 않는다`() {
        val rows = listOf(
            Row("FAILED", "TEMPORARY", null, null, "AUTO", 3),
            Row("FAILED", "DAILY_LIMIT", "ETC", "AI", "AUTO", 3),
            Row("PENDING", null, null, null, "AUTO", 3),
            Row("PROCESSING", null, null, null, "AUTO", 3),
            Row("DONE", null, "ETC", "USER", "AUTO", 3),
            Row("DONE", null, "PLACE", "AI", "LINK_MEMO", 3),
        )
        val ids = rows.map { insert(it) }
        val deleted = listOf(DENIED, UNCLASSIFIED).map { insert(it, deleted = true) }

        migrate("21")

        assertEquals(rows, ids.map { read(it) })
        assertEquals(listOf(DENIED, UNCLASSIFIED), deleted.map { read(it) })
        assertEquals(emptyMap(), backup())
    }

    @Test
    fun `옮긴 저장물의 옛 값을 백업에 남긴다`() {
        val rows = listOf(DENIED, UNCLASSIFIED, DENIED.copy(category = "PLACE", source = "USER"))
        val ids = rows.map { insert(it) }

        migrate("21")

        assertEquals(ids.zip(rows).toMap(), backup())
    }

    @Test
    fun `백업으로 되돌리면 옮긴 뒤 바뀌지 않은 저장물만 옛 값이 된다`() {
        val denied = insert(DENIED)
        val unclassified = insert(UNCLASSIFIED)
        val changed = insert(UNCLASSIFIED)
        val deleted = insert(DENIED)
        migrate("21")
        old.update(
            "update saved_item set category = 'PLACE', category_source = 'USER', version = version + 1 where id = ?",
            changed,
        )
        old.update("update saved_item set deleted_at = now() where id = ?", deleted)

        val restored = old.update(RESTORE)

        assertEquals(2, restored)
        assertEquals(DENIED.copy(version = 5), read(denied))
        assertEquals(UNCLASSIFIED.copy(version = 5), read(unclassified))
        assertEquals(Row("DONE", null, "PLACE", "USER", "AUTO", 5), read(changed))
        assertEquals(Row("DONE", null, "ETC", "AI", "LINK_MEMO", 4), read(deleted))
    }

    private fun migrate(version: String) {
        Flyway.configure().dataSource(old.dataSource).target(version).load().migrate()
    }

    private fun insert(row: Row, deleted: Boolean = false): Long {
        val number = ++sequence
        return old.queryForObject(
            """
            insert into saved_item (member_id, original_url, normalized_url, normalized_url_hash, platform, memo,
                memo_written_at, process_status, fail_code, category, category_source, collect_level, version,
                created_at, updated_at, deleted_at)
            values (1, ?, ?, ?, 'OTHER', '메모', '2026-12-01T00:00:00Z', ?, ?, ?, ?, ?, ?,
                '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', case when ? then now() end)
            returning id
            """.trimIndent(),
            Long::class.java,
            "https://example.com/$number",
            "https://example.com/$number",
            number.toString().padStart(64, '0'),
            row.status,
            row.failCode,
            row.category,
            row.source,
            row.collectLevel,
            row.version,
            deleted,
        )!!
    }

    private fun read(id: Long): Row = rows("select id as item_id, * from saved_item where id = $id").getValue(id)

    private fun backup(): Map<Long, Row> = rows("select saved_item_id as item_id, * from saved_item_move_backup")

    private fun rows(sql: String): Map<Long, Row> = old.query(sql) { row, _ ->
        row.getLong("item_id") to Row(
            row.getString("process_status"),
            row.getString("fail_code"),
            row.getString("category"),
            row.getString("category_source"),
            row.getString("collect_level"),
            row.getLong("version"),
        )
    }.toMap()

    private fun memo(id: Long): Map<String, Any?> =
        old.queryForMap("select memo, memo_written_at from saved_item where id = ?", id)

    private data class Row(
        val status: String,
        val failCode: String?,
        val category: String?,
        val source: String?,
        val collectLevel: String,
        val version: Long,
    )

    companion object {
        private const val DATABASE = "old_item_status"
        private val DENIED = Row("FAILED", "ACCESS_DENIED", null, null, "AUTO", 3)
        private val UNCLASSIFIED = Row("DONE", null, null, null, "AUTO", 3)

        /** 옮긴 것을 되돌려야 할 때 사람이 실행하는 SQL. 옮긴 뒤 version 이 바뀐(사용자가 고친) 저장물은 건드리지 않는다. */
        private val RESTORE =
            """
            update saved_item s
            set process_status = b.process_status, fail_code = b.fail_code, category = b.category,
                category_source = b.category_source, collect_level = b.collect_level,
                version = s.version + 1, updated_at = now()
            from saved_item_move_backup b
            where s.id = b.saved_item_id and s.version = b.version + 1 and s.deleted_at is null
            """.trimIndent()
    }
}
