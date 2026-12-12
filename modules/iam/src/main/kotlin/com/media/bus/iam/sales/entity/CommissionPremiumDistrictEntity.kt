package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 할증 자치구 목록 판 Exposed DAO 엔티티. 만든 뒤 바꾸지 않는다 */
class CommissionPremiumDistrictVersionEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<CommissionPremiumDistrictVersionEntity>(CommissionPremiumDistrictVersionTable) {

        /** 할증 자치구 판과 그 목록을 함께 만든다. 등록 순번은 서비스가 판 등록을 잠근 뒤 정한다 */
        fun create(
            effectiveFrom: LocalDate,
            revision: Int,
            districts: List<Pair<String, String>>,
            reason: String?,
            createdBy: UUID,
        ): CommissionPremiumDistrictVersionEntity {
            val version = new(UuidV7.generate()) {
                this.effectiveFrom = effectiveFrom
                this.revision = revision
                this.reason = reason
                this.createdBy = createdBy
                this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
            }
            districts.forEach { (sido, sigungu) -> CommissionPremiumDistrictEntity.create(version, sido, sigungu) }

            return version
        }
    }

    var effectiveFrom by CommissionPremiumDistrictVersionTable.effectiveFrom
        private set
    var revision by CommissionPremiumDistrictVersionTable.revision
        private set
    var reason by CommissionPremiumDistrictVersionTable.reason
        private set
    var createdBy by CommissionPremiumDistrictVersionTable.createdBy
        private set
    var createdAt by CommissionPremiumDistrictVersionTable.createdAt
        private set
}

/** 할증 자치구 판에 든 자치구 Exposed DAO 엔티티 */
class CommissionPremiumDistrictEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<CommissionPremiumDistrictEntity>(CommissionPremiumDistrictTable) {

        /** 판에 자치구 하나를 넣는다 */
        fun create(
            version: CommissionPremiumDistrictVersionEntity,
            sidoCode: String,
            sigunguCode: String,
        ): CommissionPremiumDistrictEntity = new(UuidV7.generate()) {
            this.version = version
            this.sidoCode = sidoCode
            this.sigunguCode = sigunguCode
        }
    }

    var version by CommissionPremiumDistrictVersionEntity referencedOn CommissionPremiumDistrictTable.versionId
        private set
    val versionId by CommissionPremiumDistrictTable.versionId
    var sidoCode by CommissionPremiumDistrictTable.sidoCode
        private set
    var sigunguCode by CommissionPremiumDistrictTable.sigunguCode
        private set
}
