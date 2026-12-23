package com.media.bus.iam.partner.service

import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 부킹 관리가 보는 회사 이름과 거래 중인지 */
data class BookingAgency(
    val name: String,
    val trading: Boolean,
)

/** 부킹 관리가 회사 이름과 거래 상태를 한 번에 읽는 서비스 */
@Service
class BookingAgencyService(
    private val salesAgencyRepository: SalesAgencyRepository,
) {

    /** 없는 회사는 맵에 없다 */
    @Transactional(readOnly = true)
    fun findByIds(agencyIds: Collection<UUID>): Map<UUID, BookingAgency> {
        if (agencyIds.isEmpty()) return emptyMap()

        return salesAgencyRepository.findAllByIds(agencyIds.toSet()).associate {
            it.id.value to BookingAgency(it.name, it.status == SalesAgencyStatus.ACTIVE)
        }
    }
}
