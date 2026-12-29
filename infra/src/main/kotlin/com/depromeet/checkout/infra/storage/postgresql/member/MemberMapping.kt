package com.depromeet.checkout.infra.storage.postgresql.member

import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

internal fun Member.toEntity() = MemberJpaEntity(
    id = id,
    nickname = nickname,
    email = email,
    acquisitionChannel = acquisitionChannel,
    status = status,
    createdAt = createdAt,
    updatedAt = updatedAt,
    withdrawnAt = withdrawnAt,
    termsAgreements = termsAgreements.map { it.toJson() },
)

internal fun MemberJpaEntity.toDomain() = Member(
    id = id,
    nickname = nickname,
    email = email,
    acquisitionChannel = acquisitionChannel,
    status = status,
    createdAt = createdAt,
    updatedAt = updatedAt,
    withdrawnAt = withdrawnAt,
    termsAgreements = termsAgreements.map { it.toTermsAgreement() },
)

private fun TermsAgreement.toJson(): Map<String, String> =
    mapOf("type" to type.name, "version" to version.toString(), "action" to action.name, "at" to at.toString())

private fun Map<String, String>.toTermsAgreement() = TermsAgreement(
    type = TermsType.valueOf(getValue("type")),
    version = getValue("version").toInt(),
    action = TermsAction.valueOf(getValue("action")),
    at = Instant.parse(getValue("at")),
)

/** [MemberJpaRepository.appendTermsAgreements] 에 넘기는 json 배열 문자열. */
internal fun List<TermsAgreement>.toJsonArray(): String = JSON.writeValueAsString(map { it.toJson() })

private val JSON: JsonMapper = JsonMapper.builder().build()

internal fun MemberCredential.toEntity() = MemberCredentialJpaEntity(
    id = id,
    memberId = memberId,
    provider = provider,
    providerUserId = providerUserId,
    createdAt = createdAt,
    revokedAt = revokedAt,
    encryptedRefreshToken = oauthToken?.encryptedRefreshToken,
    clientId = oauthToken?.clientId,
)

internal fun MemberCredentialJpaEntity.toDomain() = MemberCredential(
    id = id,
    memberId = memberId,
    provider = provider,
    providerUserId = providerUserId,
    createdAt = createdAt,
    revokedAt = revokedAt,
    oauthToken = encryptedRefreshToken?.let { OAuthToken(it, checkNotNull(clientId)) },
)
