package com.depromeet.checkout.infra.storage.postgresql.member

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.WithdrawnMember
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaMemberRepository(
    private val memberJpaRepository: MemberJpaRepository,
    private val credentialJpaRepository: MemberCredentialJpaRepository,
) : MemberRepository {
    @Transactional
    override fun save(member: Member): Member = memberJpaRepository.save(member.toEntity()).toDomain()

    override fun findById(id: Long): Member? = memberJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun lockById(id: Long): Member? = memberJpaRepository.lockById(id)?.toDomain()

    @Transactional
    override fun saveCredential(credential: MemberCredential): MemberCredential =
        credentialJpaRepository.saveAndFlush(credential.toEntity()).toDomain()

    override fun findCredentials(memberId: Long): List<MemberCredential> =
        credentialJpaRepository.findByMemberId(memberId).map { it.toDomain() }

    @Transactional
    override fun saveOAuthToken(memberId: Long, provider: AuthProvider, token: OAuthToken): Boolean =
        credentialJpaRepository.updateActiveToken(
            memberId,
            provider,
            token.encryptedRefreshToken,
            token.clientId,
        ) > 0

    override fun findSameAccountMemberIds(memberId: Long): Set<Long> =
        credentialJpaRepository.findSameAccountMemberIds(memberId).toSet()

    @Transactional
    override fun withdraw(member: Member, keepOAuthToken: Boolean): Boolean {
        val withdrawnAt = checkNotNull(member.withdrawnAt) { "탈퇴한 회원만 저장한다 id=${member.id}" }
        val updated = memberJpaRepository.updateStatusIfActive(
            member.id!!,
            member.status,
            withdrawnAt,
            member.updatedAt,
        )
        if (updated == 0) return false
        if (!keepOAuthToken) credentialJpaRepository.clearActiveTokens(member.id!!)
        credentialJpaRepository.revokeActiveByMemberId(member.id!!, withdrawnAt)
        return true
    }

    @Transactional
    override fun appendTermsAgreements(memberId: Long, agreements: List<TermsAgreement>, now: Instant): Int =
        memberJpaRepository.appendTermsAgreements(memberId, agreements.toJsonArray(), now)

    override fun findActiveCredential(provider: AuthProvider, providerUserId: String): MemberCredential? =
        credentialJpaRepository.findByProviderAndProviderUserIdAndRevokedAtIsNull(provider, providerUserId)?.toDomain()

    /**
     * 같은 계정의 활성 로그인 수단이 이미 있으면(동시에 온 첫 로그인의 늦은 쪽) 방금 저장한 회원 행을 지우고 먼저 가입한 회원을 알린다.
     * 늦은 쪽의 삽입은 먼저 가입한 쪽이 커밋할 때까지 기다리므로, 이어서 읽으면 그 로그인 수단이 보인다.
     */
    @Transactional
    override fun signUp(member: Member, provider: AuthProvider, providerUserId: String): SignUpResult {
        val saved = memberJpaRepository.save(member.toEntity()).toDomain()
        credentialJpaRepository.insertActiveIfAbsent(saved.id!!, provider.name, providerUserId, saved.createdAt)
            ?.let { return SignUpResult.SignedUp(saved) }

        memberJpaRepository.deleteById(saved.id!!)
        val existing = checkNotNull(findActiveCredential(provider, providerUserId)) {
            "로그인 수단 삽입이 충돌했는데 활성 로그인 수단이 없다. 그 사이 연결이 끊겼다. provider=$provider"
        }
        return SignUpResult.AlreadySignedUp(existing.memberId)
    }

    override fun findWithdrawnBefore(before: Instant): List<WithdrawnMember> =
        memberJpaRepository.findWithdrawnBefore(before)

    @Transactional
    override fun purgeWithdrawn(memberId: Long, before: Instant): Boolean {
        if (memberJpaRepository.deleteWithdrawnBefore(memberId, before) == 0) return false
        credentialJpaRepository.deleteAllOfMember(memberId)
        return true
    }
}
