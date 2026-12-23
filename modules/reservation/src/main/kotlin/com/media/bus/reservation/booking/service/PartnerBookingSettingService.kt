package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.PartnerBookingSettingView
import com.media.bus.reservation.booking.entity.PartnerBookingSettingEntity
import com.media.bus.reservation.booking.repository.PartnerBookingSettingRepository
import com.media.bus.reservation.support.ValueChange
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 파트너 부킹 기본 유지 기간의 트랜잭션 경계. 행이 없으면 만료 없음으로 읽고, 저장할 때 없으면 만든다 */
@Service
class PartnerBookingSettingService(
    private val settingRepository: PartnerBookingSettingRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 한 번도 바꾸지 않았으면(시드 행 포함) 바꾼 관리자와 시각이 없다 */
    @Transactional(readOnly = true)
    fun find(): PartnerBookingSettingView {
        val setting = settingRepository.find() ?: return PartnerBookingSettingView(null, null, null)
        val updatedBy = setting.updatedBy

        return PartnerBookingSettingView(setting.defaultHoldDays, updatedBy, setting.updatedAt.takeIf { updatedBy != null })
    }

    /** 지금의 기본 유지 일수. null이면 만료 없음 */
    @Transactional(readOnly = true)
    fun findDefaultHoldDays(): Int? = settingRepository.find()?.defaultHoldDays

    /** 행을 잠그고 바꾼다. 행이 없으면 만든다. 값 범위는 Facade가 본다 */
    @Transactional
    fun update(adminId: UUID, defaultHoldDays: Int?): ValueChange {
        val now = OffsetDateTime.now(KST)
        val setting = settingRepository.findForUpdate()
        val before = setting?.defaultHoldDays

        if (setting == null) {
            PartnerBookingSettingEntity.create(defaultHoldDays, adminId, now)
        } else {
            setting.change(defaultHoldDays, adminId, now)
        }

        log.info("[PartnerBookingSettingService] 기본 유지 기간 변경: adminId={}, from={}, to={}", adminId, before, defaultHoldDays)

        return ValueChange(mapOf(KEY to before?.toString()), mapOf(KEY to defaultHoldDays?.toString()))
    }

    private companion object {

        const val KEY = "defaultHoldDays"

        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
