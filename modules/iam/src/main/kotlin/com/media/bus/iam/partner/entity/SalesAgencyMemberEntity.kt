package com.media.bus.iam.partner.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 파트너 회사와 로그인 계정 연결 Exposed DAO 엔티티 */
class SalesAgencyMemberEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<SalesAgencyMemberEntity>(SalesAgencyMemberTable) {

        /** 계정을 회사에 연결한다 */
        fun create(
            agencyId: UUID,
            memberId: UUID,
            createdBy: UUID,
        ): SalesAgencyMemberEntity = new(UuidV7.generate()) {
            this.agencyId = agencyId
            this.memberId = memberId
            this.createdBy = createdBy
        }
    }

    var agencyId by SalesAgencyMemberTable.agencyId
        private set
    var memberId by SalesAgencyMemberTable.memberId
        private set
    var createdBy by SalesAgencyMemberTable.createdBy
        private set
    val createdAt by SalesAgencyMemberTable.createdAt
}
