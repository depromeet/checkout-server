package com.depromeet.checkout.infra.storage.postgresql.member

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.WithdrawnMember
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface MemberJpaRepository : JpaRepository<MemberJpaEntity, Long> {
    /** 회원 행을 `for update` 로 잠근다. 호출한 쪽의 트랜잭션이 끝날 때까지 같은 회원의 잠금은 기다린다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MemberJpaEntity m where m.id = :id")
    fun lockById(@Param("id") id: Long): MemberJpaEntity?

    /** 회원 행이 활성일 때만 상태 · 탈퇴 시각 · 수정 시각을 바꾸고 바꾼 행 수를 돌려준다. 동시에 와도 하나만 1 이다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update MemberJpaEntity m set m.status = :status, m.withdrawnAt = :withdrawnAt, m.updatedAt = :updatedAt " +
            "where m.id = :id and m.status = com.depromeet.checkout.core.member.MemberStatus.ACTIVE",
    )
    fun updateStatusIfActive(
        @Param("id") id: Long,
        @Param("status") status: MemberStatus,
        @Param("withdrawnAt") withdrawnAt: Instant,
        @Param("updatedAt") updatedAt: Instant,
    ): Int

    /** 약관 동의 이력(jsonb 배열) 뒤에 [agreementsJson] 배열을 붙인다. 행을 읽지 않아 동시에 붙여도 둘 다 남는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
            update member set terms_agreements = terms_agreements || cast(:agreements as jsonb), updated_at = :now
            where id = :id
        """,
        nativeQuery = true,
    )
    fun appendTermsAgreements(
        @Param("id") id: Long,
        @Param("agreements") agreementsJson: String,
        @Param("now") now: Instant,
    ): Int

    /** 하루 한 번이고 회원 수만큼만 행이 있어 인덱스를 두지 않는다. */
    @Query(
        "select new com.depromeet.checkout.core.member.WithdrawnMember(m.id, m.withdrawnAt) from MemberJpaEntity m " +
            "where m.status = com.depromeet.checkout.core.member.MemberStatus.WITHDRAWN and m.withdrawnAt < :before " +
            "order by m.withdrawnAt, m.id",
    )
    fun findWithdrawnBefore(@Param("before") before: Instant): List<WithdrawnMember>

    /** 되돌릴 수 없으므로 지울 때도 탈퇴 상태와 탈퇴 시각을 다시 본다. 지운 행 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "delete from MemberJpaEntity m where m.id = :id " +
            "and m.status = com.depromeet.checkout.core.member.MemberStatus.WITHDRAWN and m.withdrawnAt < :before",
    )
    fun deleteWithdrawnBefore(@Param("id") id: Long, @Param("before") before: Instant): Int
}

interface MemberCredentialJpaRepository : JpaRepository<MemberCredentialJpaEntity, Long> {
    fun findByMemberId(memberId: Long): List<MemberCredentialJpaEntity>

    /** 회원의 연결을 끊지 않은 로그인 수단을 [revokedAt] 으로 끊고 끊은 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update MemberCredentialJpaEntity c set c.revokedAt = :revokedAt " +
            "where c.memberId = :memberId and c.revokedAt is null",
    )
    fun revokeActiveByMemberId(@Param("memberId") memberId: Long, @Param("revokedAt") revokedAt: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from MemberCredentialJpaEntity c where c.memberId = :memberId")
    fun deleteAllOfMember(@Param("memberId") memberId: Long): Int

    /** 회원의 활성 로그인 수단에서 제공자 토큰을 지우고 바꾼 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update MemberCredentialJpaEntity c set c.encryptedRefreshToken = null, c.clientId = null " +
            "where c.memberId = :memberId and c.revokedAt is null",
    )
    fun clearActiveTokens(@Param("memberId") memberId: Long): Int

    /** 회원의 활성 로그인 수단에 제공자 토큰을 덮어쓰고 바꾼 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update MemberCredentialJpaEntity c " +
            "set c.encryptedRefreshToken = :encryptedRefreshToken, c.clientId = :clientId " +
            "where c.memberId = :memberId and c.provider = :provider and c.revokedAt is null",
    )
    fun updateActiveToken(
        @Param("memberId") memberId: Long,
        @Param("provider") provider: AuthProvider,
        @Param("encryptedRefreshToken") encryptedRefreshToken: String,
        @Param("clientId") clientId: String,
    ): Int

    /**
     * [memberId] 의 로그인 수단과 같은 제공자 계정인 로그인 수단의 회원 ID. 끊은 로그인 수단도 본다.
     * 인덱스 없이 표를 훑는다. `member_id` 인덱스는 V8 에서 지웠고, 끊은 행은 부분 유일 인덱스에 없다. 회원 수만큼만 행이 있어 두지 않는다(docs/architecture.md 결정 32).
     */
    @Query(
        value = """
            select distinct other.member_id from member_credential mine
            join member_credential other
              on other.provider = mine.provider and other.provider_user_id = mine.provider_user_id
            where mine.member_id = :memberId
        """,
        nativeQuery = true,
    )
    fun findSameAccountMemberIds(@Param("memberId") memberId: Long): List<Long>

    fun findByProviderAndProviderUserIdAndRevokedAtIsNull(
        provider: AuthProvider,
        providerUserId: String,
    ): MemberCredentialJpaEntity?

    /**
     * 같은 제공자 계정의 활성 로그인 수단이 없을 때만 삽입하고 새 ID 를 돌려준다. 있으면 null.
     * 유일 제약 위반으로 트랜잭션을 깨뜨리지 않아, 같은 트랜잭션에서 이어서 읽고 되돌릴 수 있다.
     * ON CONFLICT 에는 부분 유일 인덱스의 WHERE 조건까지 적어야 그 인덱스를 고른다.
     */
    @Query(
        value = """
            insert into member_credential (member_id, provider, provider_user_id, created_at)
            values (:memberId, :provider, :providerUserId, :createdAt)
            on conflict (provider, provider_user_id) where revoked_at is null do nothing
            returning id
        """,
        nativeQuery = true,
    )
    fun insertActiveIfAbsent(
        @Param("memberId") memberId: Long,
        @Param("provider") provider: String,
        @Param("providerUserId") providerUserId: String,
        @Param("createdAt") createdAt: Instant,
    ): Long?
}
