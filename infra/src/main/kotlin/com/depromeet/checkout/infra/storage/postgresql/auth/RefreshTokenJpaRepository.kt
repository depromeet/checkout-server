package com.depromeet.checkout.infra.storage.postgresql.auth

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * 리프레시 토큰. 로테이션 폐기는 "아직 폐기되지 않음" 조건을 붙인 UPDATE 로 해서, 동시에 쓰인 토큰은 한 번만 폐기된다.
 * 로그아웃 · 탈취 감지 · 애플 연결 끊김(로그인 단위), 공유 시트 세션 교체, 탈퇴한 회원의 토큰(회원 단위), 만료 정리는 행을 지운다.
 */
interface RefreshTokenJpaRepository : JpaRepository<RefreshTokenJpaEntity, Long> {
    fun findByTokenHash(tokenHash: String): RefreshTokenJpaEntity?

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RefreshTokenJpaEntity t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
    fun revoke(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RefreshTokenJpaEntity t where $OF_MEMBER")
    fun deleteAllByMemberId(@Param("memberId") memberId: Long): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RefreshTokenJpaEntity t where t.familyId = :familyId or t.webFamilyId = :familyId")
    fun deleteLogin(@Param("familyId") familyId: UUID): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RefreshTokenJpaEntity t where t.webFamilyId = :webFamilyId")
    fun deleteAllByWebFamilyId(@Param("webFamilyId") webFamilyId: UUID): Int

    /** 만료가 [expiresBefore] 전인 토큰이 하나라도 있는 로그인을 통째로 지운다. 공유 시트 토큰은 나온 웹 로그인과 한 로그인으로 본다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "delete from RefreshTokenJpaEntity t where $OF_MEMBER " +
            "and coalesce(t.webFamilyId, t.familyId) in (" +
            "select coalesce(s.webFamilyId, s.familyId) from RefreshTokenJpaEntity s " +
            "where s.memberId = :memberId and s.expiresAt < :expiresBefore)",
    )
    fun deleteLoginsWithTokenExpiringBefore(
        @Param("memberId") memberId: Long,
        @Param("expiresBefore") expiresBefore: Instant,
    ): Int

    /** 조회 없이 DELETE 한 문장으로 지운다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RefreshTokenJpaEntity t where t.expiresAt <= :time")
    fun deleteExpired(@Param("time") time: Instant): Int
}

/** 회원의 토큰. 파라미터는 memberId 다. */
private const val OF_MEMBER = "t.memberId = :memberId"
