package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.SavedLink
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * 이미 저장된 인스타그램 게시물의 비교용 주소를 새 기준(`/p/{코드}`)으로 고치는 V18.
 * 옛 스키마에 옛 값을 넣은 뒤 적용해야 해서, 같은 컨테이너에 데이터베이스를 따로 만들어 쓴다.
 */
class InstagramUrlMigrationTest : StorageTest() {
    @Autowired
    private lateinit var container: PostgreSQLContainer

    private lateinit var old: JdbcTemplate

    @BeforeEach
    fun createDatabase() {
        jdbcTemplate.execute("create database $DATABASE")
        val url = container.jdbcUrl.replace("/${container.databaseName}", "/$DATABASE")
        old = JdbcTemplate(DriverManagerDataSource(url, container.username, container.password))
        migrate("16")
    }

    @AfterEach
    fun dropDatabase() {
        jdbcTemplate.execute("drop database $DATABASE with (force)")
    }

    @Test
    fun `게시물 주소의 여러 모양을 지금 코드가 만드는 비교 주소와 같게 고친다`() {
        val urls = listOf(
            "https://instagram.com/p/AbC_1-x",
            "https://instagram.com/reel/AbC_2-x",
            "https://instagram.com/reels/AbC_3-x",
            "https://instagram.com/some.one_1/p/AbC_4-x",
            "https://instagram.com/p/AbC_5-x?img_index=3",
            "https://instagram.com/p/AbC_6-x/?img_index=3",
            "https://m.instagram.com/p/AbC_7-x",
            "https://instagram.com//p/AbC_8-x",
            "https://instagram.com//some.one_1//reel//AbC_9-x//?img_index=3",
        )
        val ids = urls.map { insert(it) }

        migrate("18")

        ids.zip(urls).forEach { (id, url) ->
            val expected = SavedLink.of(url)
            assertEquals(expected.normalizedUrl to expected.normalizedUrlHash, read(id), url)
        }
    }

    @Test
    fun `게시물이 아닌 주소와 다른 사이트는 그대로 둔다`() {
        val urls = listOf(
            "https://instagram.com/someone",
            "https://instagram.com/stories/someone/123",
            "https://instagram.com/reels/audio/123",
            "https://instagram.com/share/p/BAabc",
            "https://instagram.com//share//p/BAabc",
            "https://instagram.com//reels//audio",
            "https://instagram.com/p/AbC/liked_by",
            "https://fakeinstagram.com/p/AbC",
            "https://example.com/a?u=https://instagram.com/p/AbC",
        )
        val ids = urls.map { insert(it) }

        migrate("18")

        ids.zip(urls).forEach { (id, url) ->
            assertEquals(url to hash(url), read(id), url)
            assertEquals(url, SavedLink.of(url).normalizedUrl, url)
        }
    }

    @Test
    fun `같은 회원이 같은 게시물을 여러 번 저장했으면 하나만 고치고 나머지는 그대로 둔다`() {
        val oldest = insert("https://instagram.com/reel/Same")
        val later = insert("https://instagram.com/reels/Same")
        val otherMember = insert("https://instagram.com/reels/Same", memberId = 2)
        val already = insert("https://instagram.com/p/Kept")
        val alreadyReel = insert("https://instagram.com/reel/Kept")
        val deleted = insert("https://instagram.com/reel/Gone", deleted = true)

        migrate("18")

        assertEquals(
            mapOf(
                oldest to "https://instagram.com/p/Same",
                later to "https://instagram.com/reels/Same",
                otherMember to "https://instagram.com/p/Same",
                already to "https://instagram.com/p/Kept",
                alreadyReel to "https://instagram.com/reel/Kept",
                deleted to "https://instagram.com/reel/Gone",
            ),
            listOf(oldest, later, otherMember, already, alreadyReel, deleted).associateWith { read(it).first },
        )
    }

    private fun migrate(version: String) {
        Flyway.configure().dataSource(old.dataSource).target(version).load().migrate()
    }

    private fun insert(url: String, memberId: Long = 1, deleted: Boolean = false): Long = old.queryForObject(
        """
        insert into saved_item (member_id, original_url, normalized_url, normalized_url_hash, platform, collect_level,
            process_status, version, created_at, updated_at, deleted_at)
        values (?, ?, ?, ?, 'OTHER', 'LINK_MEMO', 'DONE', 0, now(), now(), case when ? then now() end)
        returning id
        """.trimIndent(),
        Long::class.java,
        memberId,
        url,
        url,
        hash(url),
        deleted,
    )!!

    private fun read(id: Long): Pair<String, String> = old.queryForObject(
        "select normalized_url, normalized_url_hash from saved_item where id = ?",
        { row, _ -> row.getString(1) to row.getString(2) },
        id,
    )!!

    private fun hash(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val DATABASE = "instagram_url_migration"
    }
}
