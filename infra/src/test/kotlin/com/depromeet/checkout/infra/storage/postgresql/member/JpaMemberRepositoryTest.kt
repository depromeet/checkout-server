package com.depromeet.checkout.infra.storage.postgresql.member

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.signedUpMember
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JpaMemberRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Test
    fun `저장한 회원을 ID 로 조회한다`() {
        val saved = memberRepository.save(Member.create("나현", null, NOW))

        val found = memberRepository.findById(assertNotNull(saved.id))

        assertEquals(saved, found)
    }

    @Test
    fun `같은 카카오 계정의 활성 로그인 수단은 두 개 만들 수 없다`() {
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!
        memberRepository.saveCredential(MemberCredential.create(memberId, AuthProvider.KAKAO, "kakao-1", NOW))

        assertFailsWith<DataIntegrityViolationException> {
            memberRepository.saveCredential(MemberCredential.create(memberId, AuthProvider.KAKAO, "kakao-1", NOW))
        }
    }

    @Test
    fun `탈퇴를 저장하면 회원은 탈퇴 상태가 되고 로그인 수단은 연결을 끊은 상태가 된다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-withdraw",
        ).signedUpMember()

        val withdrawn = memberRepository.withdraw(member.withdraw(LATER))

        assertTrue(withdrawn)
        val found = assertNotNull(memberRepository.findById(member.id!!))
        assertEquals(MemberStatus.WITHDRAWN, found.status)
        assertEquals(LATER, found.withdrawnAt)
        assertEquals(listOf(LATER), memberRepository.findCredentials(member.id!!).map { it.revokedAt })
        assertNull(memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-withdraw"))
    }

    @Test
    fun `기준 시각보다 먼저 탈퇴한 회원만 먼저 탈퇴한 순서로 찾는다`() {
        memberRepository.signUpAgreed("kakao-active", NOW)
        val later = withdrawnMember("kakao-later", LATER.minusSeconds(1))
        val earlier = withdrawnMember("kakao-earlier", NOW)
        withdrawnMember("kakao-exact", LATER)

        val found = memberRepository.findWithdrawnBefore(LATER)

        assertEquals(listOf(earlier, later), found.map { it.id })
    }

    /** 한 회원의 행 때문에 목록 전체가 실패하면 그날 아무도 지우지 못한다. */
    @Test
    fun `도메인 모델로 읽을 수 없는 회원이 섞여도 탈퇴한 회원을 모두 찾는다`() {
        val unreadable = withdrawnMember("kakao-unreadable", NOW)
        val other = withdrawnMember("kakao-other", NOW.plusSeconds(1))
        jdbcTemplate.update(
            "update member set terms_agreements = replace(terms_agreements::text, 'AI_TRANSFER', 'REMOVED_TERMS')::jsonb where id = ?",
            unreadable,
        )
        assertFails { memberRepository.findById(unreadable) }

        val found = memberRepository.findWithdrawnBefore(LATER)

        assertEquals(listOf(unreadable, other), found.map { it.id })
    }

    @Test
    fun `기준 시각보다 먼저 탈퇴한 회원이면 회원 행과 로그인 수단을 없앤다`() {
        val memberId = withdrawnMember("kakao-purge", NOW)

        val purged = memberRepository.purgeWithdrawn(memberId, LATER)

        assertTrue(purged)
        assertNull(memberRepository.findById(memberId))
        assertEquals(emptyList(), memberRepository.findCredentials(memberId))
    }

    @Test
    fun `활성 회원이나 기준 시각에 탈퇴한 회원은 없애지 않는다`() {
        val active = memberRepository.signUpAgreed("kakao-active", NOW)
        val exact = withdrawnMember("kakao-exact", LATER)

        val purged = listOf(active, exact).map { memberRepository.purgeWithdrawn(it, LATER) }

        assertEquals(listOf(false, false), purged)
        listOf(active, exact).forEach {
            assertNotNull(memberRepository.findById(it))
            assertEquals(1, memberRepository.findCredentials(it).size)
        }
    }

    @Test
    fun `애플 로그인 수단에 토큰을 저장하고 다시 저장하면 덮어쓴다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.APPLE,
            "apple-token",
        ).signedUpMember()

        val first = memberRepository.saveOAuthToken(member.id!!, AuthProvider.APPLE, OAuthToken("old", "ios"))
        val second = memberRepository.saveOAuthToken(member.id!!, AuthProvider.APPLE, OAuthToken("new", "ios-2"))

        assertTrue(first)
        assertTrue(second)
        assertEquals(OAuthToken("new", "ios-2"), memberRepository.findCredentials(member.id!!).single().oauthToken)
    }

    @Test
    fun `탈퇴하면 애플 토큰을 지우고 그 뒤에는 다시 가입한 회원의 것도 바꾸지 않는다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.APPLE,
            "apple-withdraw",
        ).signedUpMember()
        memberRepository.saveOAuthToken(member.id!!, AuthProvider.APPLE, OAuthToken("token", "ios"))

        memberRepository.withdraw(member.withdraw(LATER))
        val rejoined = memberRepository.signUp(
            Member.create("나현", null, LATER),
            AuthProvider.APPLE,
            "apple-withdraw",
        ).signedUpMember()
        val savedAfter = memberRepository.saveOAuthToken(member.id!!, AuthProvider.APPLE, OAuthToken("late", "ios"))

        assertFalse(savedAfter)
        assertNull(memberRepository.findCredentials(member.id!!).single().oauthToken)
        assertNull(memberRepository.findCredentials(rejoined.id!!).single().oauthToken)
    }

    @Test
    fun `애플 연결을 끊지 못한 채 탈퇴하면 로그인 수단은 끊고 토큰은 남긴다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.APPLE,
            "apple-withdraw-keep",
        ).signedUpMember()
        memberRepository.saveOAuthToken(member.id!!, AuthProvider.APPLE, OAuthToken("token", "ios"))

        memberRepository.withdraw(member.withdraw(LATER), keepOAuthToken = true)

        val credential = memberRepository.findCredentials(member.id!!).single()
        assertEquals(LATER, credential.revokedAt)
        assertEquals(OAuthToken("token", "ios"), credential.oauthToken)
    }

    @Test
    fun `카카오 로그인 수단에는 토큰이 없다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-no-token",
        ).signedUpMember()

        assertNull(memberRepository.findCredentials(member.id!!).single().oauthToken)
    }

    @Test
    fun `이미 탈퇴한 회원이면 아무것도 바꾸지 않고 거짓을 돌려준다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-twice",
        ).signedUpMember()
        memberRepository.withdraw(member.withdraw(LATER))

        val withdrawn = memberRepository.withdraw(member.withdraw(LATER.plusSeconds(60)))

        assertFalse(withdrawn)
        assertEquals(LATER, memberRepository.findById(member.id!!)?.withdrawnAt)
    }

    @Test
    fun `같은 회원의 탈퇴가 동시에 와도 하나만 탈퇴로 바꾼다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-concurrent",
        ).signedUpMember()
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        val results = try {
            val futures = (1..2).map { i ->
                executor.submit(
                    Callable {
                        ready.await()
                        memberRepository.withdraw(member.withdraw(LATER.plusSeconds(i.toLong())))
                    },
                )
            }
            ready.countDown()
            futures.map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, results.count { it })
    }

    @Test
    fun `탈퇴한 회원의 카카오 계정으로 새 회원이 가입할 수 있다`() {
        val old = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-rejoin",
        ).signedUpMember()
        memberRepository.withdraw(old.withdraw(LATER))

        val rejoined = memberRepository.signUp(
            Member.create("나현", null, LATER),
            AuthProvider.KAKAO,
            "kakao-rejoin",
        ).signedUpMember()

        assertEquals(rejoined.id, memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-rejoin")?.memberId)
    }

    @Test
    fun `같은 카카오 계정으로 탈퇴하고 다시 가입한 회원들을 함께 찾는다`() {
        val first = signUp("kakao-same-account")
        memberRepository.withdraw(first.withdraw(LATER))
        val second = signUp("kakao-same-account")
        memberRepository.withdraw(second.withdraw(LATER))
        val third = signUp("kakao-same-account")
        signUp("kakao-other-account")

        val ids = memberRepository.findSameAccountMemberIds(third.id!!)

        assertEquals(setOf(first.id, second.id, third.id), ids)
    }

    @Test
    fun `애플 계정으로 다시 가입한 회원도 함께 찾고 번호가 같은 카카오 계정은 섞지 않는다`() {
        val before = signUp("same-user-id", AuthProvider.APPLE)
        memberRepository.withdraw(before.withdraw(LATER))
        val after = signUp("same-user-id", AuthProvider.APPLE)
        signUp("same-user-id")

        val ids = memberRepository.findSameAccountMemberIds(after.id!!)

        assertEquals(setOf(before.id, after.id), ids)
    }

    @Test
    fun `로그인 수단이 없는 회원은 같은 계정 회원이 없다`() {
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!

        assertEquals(emptySet(), memberRepository.findSameAccountMemberIds(memberId))
    }

    @Test
    fun `연결을 끊은 카카오 계정으로 다시 가입할 수 있다`() {
        val oldMemberId = memberRepository.save(Member.create("나현", null, NOW)).id!!
        memberRepository.saveCredential(
            MemberCredential.create(oldMemberId, AuthProvider.KAKAO, "kakao-1", NOW).copy(revokedAt = NOW),
        )
        val newMemberId = memberRepository.save(Member.create("나현", null, NOW)).id!!

        memberRepository.saveCredential(MemberCredential.create(newMemberId, AuthProvider.KAKAO, "kakao-1", NOW))

        assertEquals(1, memberRepository.findCredentials(newMemberId).size)
    }

    @Test
    fun `제공자 계정으로 연결을 끊지 않은 로그인 수단을 찾는다`() {
        val oldMemberId = memberRepository.save(Member.create("예전", null, NOW)).id!!
        memberRepository.saveCredential(
            MemberCredential.create(oldMemberId, AuthProvider.KAKAO, "kakao-1", NOW).copy(revokedAt = NOW),
        )
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!
        memberRepository.saveCredential(MemberCredential.create(memberId, AuthProvider.KAKAO, "kakao-1", NOW))

        val found = memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-1")

        assertEquals(memberId, found?.memberId)
        assertNull(memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-2"))
    }

    @Test
    fun `가입하면 회원과 로그인 수단을 함께 저장한다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-1",
        ).signedUpMember()

        assertEquals(member, memberRepository.findById(assertNotNull(member.id)))
        assertEquals(member.id, memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-1")?.memberId)
    }

    @Test
    fun `이미 가입한 제공자 계정으로 가입하면 회원도 저장하지 않고 먼저 가입한 회원을 알린다`() {
        val first = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-1",
        ).signedUpMember()

        val result = memberRepository.signUp(Member.create("중복", null, NOW), AuthProvider.KAKAO, "kakao-1")

        assertEquals(SignUpResult.AlreadySignedUp(first.id!!), result)
        assertEquals(
            0,
            jdbcTemplate.queryForObject("select count(*) from member where nickname = '중복'", Int::class.java),
        )
    }

    @Test
    fun `약관 동의 철회 다시 동의를 회원 행에 쌓고 마지막 기록으로 판단한다`() {
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!
        val agreedOnce = TermsType.entries.map { record(it, TermsAction.AGREED, 0) }
        memberRepository.appendTermsAgreements(memberId, agreedOnce, NOW)
        memberRepository.appendTermsAgreements(
            memberId,
            listOf(record(TermsType.SERVICE, TermsAction.WITHDRAWN, 60)),
            NOW,
        )
        val withdrawn = memberRepository.findById(memberId)!!

        memberRepository.appendTermsAgreements(
            memberId,
            listOf(record(TermsType.SERVICE, TermsAction.AGREED, 120)),
            LATER,
        )

        val agreedAgain = memberRepository.findById(memberId)!!
        assertEquals(setOf(TermsType.SERVICE), withdrawn.missingRequiredTerms())
        assertEquals(emptySet(), agreedAgain.missingRequiredTerms())
        assertEquals(
            agreedOnce + record(TermsType.SERVICE, TermsAction.WITHDRAWN, 60) +
                record(TermsType.SERVICE, TermsAction.AGREED, 120),
            agreedAgain.termsAgreements,
        )
        assertEquals(LATER, agreedAgain.updatedAt)
    }

    @Test
    fun `약관 기록은 종류와 버전과 동작과 UTC 시각을 json 으로 저장한다`() {
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!

        memberRepository.appendTermsAgreements(memberId, listOf(record(TermsType.SERVICE, TermsAction.AGREED, 0)), NOW)

        val stored = jdbcTemplate.queryForMap(
            """
            select terms_agreements -> 0 ->> 'type' as type, terms_agreements -> 0 ->> 'version' as version,
                   terms_agreements -> 0 ->> 'action' as action, terms_agreements -> 0 ->> 'at' as at,
                   jsonb_array_length(terms_agreements) as size
            from member where id = ?
            """.trimIndent(),
            memberId,
        )
        assertEquals("SERVICE", stored["type"])
        assertEquals(TermsType.SERVICE.currentVersion.toString(), stored["version"])
        assertEquals("AGREED", stored["action"])
        assertEquals("2026-11-21T03:00:00Z", stored["at"])
        assertEquals(1, stored["size"])
    }

    @Test
    fun `약관 기록을 동시에 붙여도 둘 다 남는다`() {
        val memberId = memberRepository.save(Member.create("나현", null, NOW)).id!!
        val records =
            listOf(record(TermsType.SERVICE, TermsAction.AGREED, 0), record(TermsType.PRIVACY, TermsAction.AGREED, 0))
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(records.size)

        try {
            val futures = records.map { record ->
                executor.submit(
                    Callable {
                        ready.await()
                        memberRepository.appendTermsAgreements(memberId, listOf(record), NOW)
                    },
                )
            }
            ready.countDown()
            futures.forEach { assertEquals(1, it.get(10, TimeUnit.SECONDS)) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(records.toSet(), memberRepository.findById(memberId)!!.termsAgreements.toSet())
    }

    @Test
    fun `회원을 다시 저장해도 약관 기록은 바뀌지 않는다`() {
        val member = memberRepository.save(Member.create("나현", null, NOW))
        memberRepository.appendTermsAgreements(
            member.id!!,
            listOf(record(TermsType.SERVICE, TermsAction.AGREED, 0)),
            NOW,
        )

        memberRepository.save(member.copy(nickname = "바뀐 닉네임", updatedAt = LATER))

        val found = memberRepository.findById(member.id!!)!!
        assertEquals("바뀐 닉네임", found.nickname)
        assertEquals(listOf(record(TermsType.SERVICE, TermsAction.AGREED, 0)), found.termsAgreements)
    }

    @Test
    fun `약관에 동의하지 않은 회원은 빈 목록으로 읽힌다`() {
        val member = memberRepository.save(Member.create("나현", null, NOW))

        assertEquals(emptyList(), memberRepository.findById(member.id!!)!!.termsAgreements)
    }

    private fun signUp(providerUserId: String, provider: AuthProvider = AuthProvider.KAKAO): Member =
        memberRepository.signUp(Member.create("나현", null, NOW), provider, providerUserId).signedUpMember()

    private fun record(type: TermsType, action: TermsAction, secondsAfter: Long) =
        TermsAgreement(type, type.currentVersion, action, NOW.plusSeconds(secondsAfter))

    private fun withdrawnMember(providerUserId: String, withdrawnAt: Instant): Long {
        val memberId = memberRepository.signUpAgreed(providerUserId, NOW)
        check(memberRepository.withdraw(memberRepository.findById(memberId)!!.withdraw(withdrawnAt)))
        return memberId
    }

    companion object {
        private val LATER: Instant = StorageTest.NOW.plusSeconds(600)
    }
}
