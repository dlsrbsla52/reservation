package com.media.bus.iam.partner.repository

import com.media.bus.iam.partner.entity.SalesAgencyMemberEntity
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.springframework.stereotype.Repository
import java.util.*

/** 파트너 회사와 계정 연결 Repository */
@Repository
class SalesAgencyMemberRepository {

    fun findByMemberId(memberId: UUID): SalesAgencyMemberEntity? =
        SalesAgencyMemberEntity.find { SalesAgencyMemberTable.memberId eq memberId }.firstOrNull()

    /** 회사에 연결된 계정을 만든 순서로 돌려준다 */
    fun findByAgencyId(agencyId: UUID): List<SalesAgencyMemberEntity> =
        SalesAgencyMemberEntity.find { SalesAgencyMemberTable.agencyId eq agencyId }
            .orderBy(SalesAgencyMemberTable.createdAt to SortOrder.ASC, SalesAgencyMemberTable.id to SortOrder.ASC)
            .toList()

    /** 이 회사에 연결된 계정이 아니면 null이다 */
    fun findByAgencyIdAndMemberId(agencyId: UUID, memberId: UUID): SalesAgencyMemberEntity? =
        SalesAgencyMemberEntity.find { (SalesAgencyMemberTable.agencyId eq agencyId) and (SalesAgencyMemberTable.memberId eq memberId) }
            .firstOrNull()

    /** 계정이 속한 회사가 거래 중일 때만 그 회사를 돌려준다. 연결이 없거나 거래가 중지됐으면 null이다 */
    fun findTradingAgencyByMemberId(memberId: UUID): SalesAgencyEntity? =
        findByMemberId(memberId)
            ?.let { SalesAgencyEntity.findById(it.agencyId) }
            ?.takeIf { it.status == SalesAgencyStatus.ACTIVE }
}
