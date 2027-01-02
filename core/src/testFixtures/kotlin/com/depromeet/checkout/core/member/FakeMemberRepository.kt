package com.depromeet.checkout.core.member

import java.time.Instant

/**
 * 메모리에 저장하는 [MemberRepository]. 번호 발급과 유일 제약(활성 로그인 수단)을 실제 구현처럼 지킨다.
 * 가입([signUp])은 실제 구현처럼 이미 있는 활성 로그인 수단을 [SignUpResult.AlreadySignedUp] 으로 알리고 아무것도 저장하지 않는다.
 * 로그인 수단 저장([saveCredential])의 유일 제약 위반은 실제 구현이 Spring 예외를 던지고, 이 구현은 [IllegalStateException] 을 던진다.
 */
class FakeMemberRepository : MemberRepository {
    private val members = mutableMapOf<Long, Member>()
    private val credentials = mutableListOf<MemberCredential>()
    private var sequence = 0L

    /** 실제 구현처럼 이미 있는 회원을 저장할 때는 약관 동의 이력을 바꾸지 않는다. */
    override fun save(member: Member): Member {
        val existing = member.id?.let { members[it] }
        val saved = member.copy(
            id = member.id ?: ++sequence,
            termsAgreements = existing?.termsAgreements ?: member.termsAgreements,
        )
        members[saved.id!!] = saved
        return saved
    }

    override fun findById(id: Long): Member? = members[id]

    /** 메모리 구현은 한 스레드에서 쓰므로 잠그지 않는다. */
    /** [lockById] 가 행을 잠그고 돌아오기 직전에 부른다. 잠금을 기다리는 사이 다른 쪽이 먼저 끝난 경합을 흉내 낸다. */
    var beforeLocked: ((id: Long) -> Unit)? = null

    override fun lockById(id: Long): Member? {
        beforeLocked?.invoke(id)
        return members[id]
    }

    override fun saveCredential(credential: MemberCredential): MemberCredential {
        if (credential.revokedAt == null) {
            check(findActiveCredential(credential.provider, credential.providerUserId) == null) { "활성 로그인 수단 중복" }
        }
        val saved = credential.copy(id = credential.id ?: ++sequence)
        credentials.removeIf { it.id == saved.id }
        credentials += saved
        return saved
    }

    override fun findCredentials(memberId: Long): List<MemberCredential> = credentials.filter {
        it.memberId == memberId
    }

    override fun findActiveCredential(provider: AuthProvider, providerUserId: String): MemberCredential? =
        credentials.find { it.provider == provider && it.providerUserId == providerUserId && it.revokedAt == null }

    override fun saveOAuthToken(memberId: Long, provider: AuthProvider, token: OAuthToken): Boolean {
        val credential = credentials.find {
            it.memberId == memberId && it.provider == provider && it.revokedAt == null
        } ?: return false
        credentials[credentials.indexOf(credential)] = credential.copy(oauthToken = token)
        return true
    }

    override fun findSameAccountMemberIds(memberId: Long): Set<Long> {
        val accounts = findCredentials(memberId).map { it.provider to it.providerUserId }.toSet()
        return credentials.filter { (it.provider to it.providerUserId) in accounts }.map { it.memberId }.toSet()
    }

    override fun signUp(member: Member, provider: AuthProvider, providerUserId: String): SignUpResult {
        findActiveCredential(provider, providerUserId)?.let { return SignUpResult.AlreadySignedUp(it.memberId) }
        val saved = save(member)
        saveCredential(MemberCredential.create(saved.id!!, provider, providerUserId, saved.createdAt))
        return SignUpResult.SignedUp(saved)
    }

    override fun withdraw(member: Member, keepOAuthToken: Boolean): Boolean {
        val withdrawnAt = checkNotNull(member.withdrawnAt) { "탈퇴한 회원만 저장한다" }
        if (members[member.id]?.status != MemberStatus.ACTIVE) return false
        save(member)
        credentials.replaceAll {
            if (it.memberId == member.id &&
                it.revokedAt == null
            ) {
                it.copy(revokedAt = withdrawnAt, oauthToken = it.oauthToken.takeIf { keepOAuthToken })
            } else {
                it
            }
        }
        return true
    }

    override fun appendTermsAgreements(memberId: Long, agreements: List<TermsAgreement>, now: Instant): Int {
        val member = members[memberId] ?: return 0
        members[memberId] = member.copy(termsAgreements = member.termsAgreements + agreements, updatedAt = now)
        return 1
    }

    override fun findWithdrawnBefore(before: Instant): List<WithdrawnMember> =
        members.values.filter { it.isWithdrawnBefore(before) }
            .map { WithdrawnMember(it.id!!, it.withdrawnAt!!) }
            .sortedWith(compareBy({ it.withdrawnAt }, { it.id }))

    override fun purgeWithdrawn(memberId: Long, before: Instant): Boolean {
        if (members[memberId]?.isWithdrawnBefore(before) != true) return false
        members.remove(memberId)
        credentials.removeIf { it.memberId == memberId }
        return true
    }

    private fun Member.isWithdrawnBefore(before: Instant) =
        status == MemberStatus.WITHDRAWN && withdrawnAt!!.isBefore(before)
}
