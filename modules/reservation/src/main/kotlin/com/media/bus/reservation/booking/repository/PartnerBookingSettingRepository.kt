package com.media.bus.reservation.booking.repository

import com.media.bus.reservation.booking.entity.PartnerBookingSettingEntity
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import org.jetbrains.exposed.v1.core.eq
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/** 파트너 부킹 설정(한 줄) 저장소 */
@Repository
class PartnerBookingSettingRepository {

    /** 설정 행. 한 번도 저장하지 않았으면 null이다 */
    @Transactional(readOnly = true)
    fun find(): PartnerBookingSettingEntity? =
        PartnerBookingSettingEntity.find { PartnerBookingSettingTable.id eq PartnerBookingSettingTable.SINGLE_ID }.firstOrNull()

    /** 바꾸기 전에 설정 행을 잠근다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findForUpdate(): PartnerBookingSettingEntity? =
        PartnerBookingSettingEntity.find { PartnerBookingSettingTable.id eq PartnerBookingSettingTable.SINGLE_ID }.forUpdate().firstOrNull()
}
