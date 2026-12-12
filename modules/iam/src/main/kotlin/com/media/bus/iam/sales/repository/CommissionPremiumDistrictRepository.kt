package com.media.bus.iam.sales.repository

import com.media.bus.iam.sales.entity.CommissionPremiumDistrictEntity
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictTable
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionEntity
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.*

/** 할증 자치구 목록 판 Repository */
@Repository
class CommissionPremiumDistrictRepository {

    /** 판을 최신 적용 순(시작일, 등록 순번 내림차순)으로 돌려준다 */
    fun findAllVersions(): List<CommissionPremiumDistrictVersionEntity> =
        CommissionPremiumDistrictVersionEntity.all().orderBy(*LATEST_FIRST).toList()

    /** 기준일에 적용되는 판. 시작일이 기준일 이하인 것 중 가장 늦고, 같으면 등록 순번이 큰 판이다 */
    fun findEffectiveVersion(date: LocalDate): CommissionPremiumDistrictVersionEntity? =
        CommissionPremiumDistrictVersionEntity.find { CommissionPremiumDistrictVersionTable.effectiveFrom lessEq date }
            .orderBy(*LATEST_FIRST).limit(1).firstOrNull()

    /** 판별 자치구를 시도·자치구 순으로 돌려준다 */
    fun findDistricts(versionIds: Collection<UUID>): Map<UUID, List<CommissionPremiumDistrictEntity>> {
        if (versionIds.isEmpty()) return emptyMap()

        return CommissionPremiumDistrictEntity
            .find { CommissionPremiumDistrictTable.versionId inList versionIds.map { EntityID(it, CommissionPremiumDistrictVersionTable) } }
            .orderBy(CommissionPremiumDistrictTable.sidoCode to SortOrder.ASC, CommissionPremiumDistrictTable.sigunguCode to SortOrder.ASC)
            .groupBy { it.versionId.value }
    }

    /** 할증 자치구 판 등록을 트랜잭션이 끝날 때까지 직렬화한다 */
    fun lockVersions() = lockUntilCommit("auth.commission_premium_district_version")

    /** 시작일의 다음 등록 순번. 판 등록을 잠근 뒤 부른다 */
    fun nextRevision(effectiveFrom: LocalDate): Int {
        val max = CommissionPremiumDistrictVersionTable.revision.max()

        return (
            CommissionPremiumDistrictVersionTable.select(max)
                .where { CommissionPremiumDistrictVersionTable.effectiveFrom eq effectiveFrom }
                .firstOrNull()?.get(max) ?: 0
            ) + 1
    }

    private companion object {

        val LATEST_FIRST = arrayOf(
            CommissionPremiumDistrictVersionTable.effectiveFrom to SortOrder.DESC,
            CommissionPremiumDistrictVersionTable.revision to SortOrder.DESC,
        )
    }
}
