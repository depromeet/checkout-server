package com.depromeet.checkout.infra.storage.postgresql.auth

import com.depromeet.checkout.core.auth.RefreshToken
import com.depromeet.checkout.core.auth.RefreshTokenRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JpaRefreshTokenRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @Test
    fun `저장한 토큰을 해시로 찾는다`() {
        val saved = refreshTokenRepository.save(token(memberId = 1, hash = HASH_A))

        val found = refreshTokenRepository.findByTokenHash(HASH_A)

        assertEquals(saved, found)
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
    }

    @Test
    fun `같은 해시의 토큰은 두 개 저장할 수 없다`() {
        refreshTokenRepository.save(token(memberId = 1, hash = HASH_A))

        assertFailsWith<DataIntegrityViolationException> {
            refreshTokenRepository.save(token(memberId = 2, hash = HASH_A))
        }
    }

    @Test
    fun `폐기되지 않은 토큰만 폐기하고 두 번째 폐기는 아무것도 바꾸지 않는다`() {
        val saved = refreshTokenRepository.save(token(memberId = 1, hash = HASH_A))
        val later = NOW.plus(Duration.ofMinutes(1))

        val first = refreshTokenRepository.revoke(saved.id!!, NOW)
        val second = refreshTokenRepository.revoke(saved.id!!, later)

        assertTrue(first)
        assertFalse(second)
        assertEquals(NOW, refreshTokenRepository.findByTokenHash(HASH_A)?.revokedAt)
    }

    @Test
    fun `회원의 토큰을 폐기 여부와 무관하게 모두 지우고 다른 회원의 토큰은 남긴다`() {
        refreshTokenRepository.save(token(memberId = 1, hash = HASH_A))
        val rotated = refreshTokenRepository.save(token(memberId = 1, hash = HASH_B))
        refreshTokenRepository.revoke(rotated.id!!, NOW)
        refreshTokenRepository.save(token(memberId = 2, hash = HASH_C))

        val deleted = refreshTokenRepository.deleteAllByMemberId(1)

        assertEquals(2, deleted)
        assertNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_C))
    }

    @Test
    fun `같은 로그인 묶음의 토큰을 폐기 여부와 무관하게 모두 지우고 다른 묶음은 남긴다`() {
        val family = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(1, HASH_A, family, NOW))
        val rotated = refreshTokenRepository.save(RefreshToken.create(1, HASH_B, family, NOW))
        refreshTokenRepository.revoke(rotated.id!!, NOW)
        refreshTokenRepository.save(RefreshToken.create(1, HASH_C, UUID.randomUUID(), NOW))

        val deleted = refreshTokenRepository.deleteLogin(family)

        assertEquals(2, deleted)
        assertNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_C))
    }

    @Test
    fun `웹 로그인을 지우면 거기서 나온 공유 시트 세션도 지우고 다른 로그인의 것은 남긴다`() {
        val web = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(1, HASH_A, web, NOW))
        refreshTokenRepository.save(shareToken(HASH_B, web))
        refreshTokenRepository.save(shareToken(HASH_C, UUID.randomUUID()))

        val deleted = refreshTokenRepository.deleteLogin(web)

        assertEquals(2, deleted)
        assertNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_C))
    }

    @Test
    fun `공유 시트 세션을 지우면 웹 로그인은 남긴다`() {
        val web = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(1, HASH_A, web, NOW))
        val share = refreshTokenRepository.save(shareToken(HASH_B, web))

        val deleted = refreshTokenRepository.deleteLogin(share.familyId)

        assertEquals(1, deleted)
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
    }

    @Test
    fun `공유 시트 세션을 바꾸면 같은 웹 로그인의 이전 세션만 폐기 여부와 무관하게 지우고 새 토큰을 저장한다`() {
        val web = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(1, HASH_A, web, NOW))
        val old = refreshTokenRepository.save(shareToken(HASH_B, web))
        refreshTokenRepository.revoke(old.id!!, NOW)
        refreshTokenRepository.save(shareToken(HASH_C, UUID.randomUUID()))

        val deleted = refreshTokenRepository.replaceShareSession(shareToken(HASH_D, web))

        assertEquals(1, deleted)
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_C))
        assertEquals(web, refreshTokenRepository.findByTokenHash(HASH_D)?.webFamilyId)
    }

    @Test
    fun `그 시각 전에 시작한 로그인만 재발급한 토큰과 공유 시트 세션까지 지운다`() {
        val time = NOW.plusSeconds(30)
        val after = NOW.plusSeconds(60)
        val old = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(1, HASH_A, old, NOW))
        refreshTokenRepository.save(RefreshToken.create(1, HASH_B, old, after))
        refreshTokenRepository.save(RefreshToken.create(1, HASH_C, UUID.randomUUID(), after, webFamilyId = old))
        refreshTokenRepository.save(RefreshToken.create(1, HASH_D, UUID.randomUUID(), time))
        refreshTokenRepository.save(RefreshToken.create(2, HASH_E, UUID.randomUUID(), NOW))

        val deleted = refreshTokenRepository.deleteLoginsStartedBefore(1, time)

        assertEquals(3, deleted)
        for (hash in listOf(HASH_A, HASH_B, HASH_C)) assertNull(refreshTokenRepository.findByTokenHash(hash))
        for (hash in listOf(HASH_D, HASH_E)) assertNotNull(refreshTokenRepository.findByTokenHash(hash))
    }

    @Test
    fun `만료된 토큰만 지우고 만료 전인 토큰은 폐기 여부와 상관없이 남긴다`() {
        val expiresAt = NOW.plus(RefreshToken.VALIDITY)
        refreshTokenRepository.save(token(memberId = 1, hash = HASH_A))
        val expiredRevoked = refreshTokenRepository.save(token(memberId = 1, hash = HASH_B))
        refreshTokenRepository.revoke(expiredRevoked.id!!, NOW)
        val later = NOW.plusSeconds(60)
        refreshTokenRepository.save(RefreshToken.create(1, HASH_C, UUID.randomUUID(), later))
        val liveRevoked = refreshTokenRepository.save(RefreshToken.create(1, HASH_D, UUID.randomUUID(), later))
        refreshTokenRepository.revoke(liveRevoked.id!!, later)

        val deleted = refreshTokenRepository.deleteExpired(expiresAt)

        assertEquals(2, deleted)
        assertNull(refreshTokenRepository.findByTokenHash(HASH_A))
        assertNull(refreshTokenRepository.findByTokenHash(HASH_B))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_C))
        assertNotNull(refreshTokenRepository.findByTokenHash(HASH_D)?.revokedAt)
    }

    private fun shareToken(hash: String, webFamilyId: UUID) =
        RefreshToken.create(1, hash, UUID.randomUUID(), NOW, webFamilyId)

    private fun token(memberId: Long, hash: String) = RefreshToken.create(memberId, hash, UUID.randomUUID(), NOW)

    companion object {
        private val HASH_A = "a".repeat(64)
        private val HASH_B = "b".repeat(64)
        private val HASH_C = "c".repeat(64)
        private val HASH_D = "d".repeat(64)
        private val HASH_E = "e".repeat(64)
    }
}
