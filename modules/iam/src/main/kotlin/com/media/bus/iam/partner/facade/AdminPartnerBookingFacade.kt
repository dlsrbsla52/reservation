package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import java.time.OffsetDateTime
import java.util.*

/** 부킹 관리 Facade. 여러 건은 한 건씩 처리하고 성공한 건마다 감사 로그를 남긴다 */
class AdminPartnerBookingFacade {

    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<AdminPartnerBooking> = TODO()

    fun findBooking(bookingId: UUID): AdminPartnerBookingDetail = TODO()

    /** 구역과 등급을 다시 확인하고 승인한다 */
    fun approve(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String?,
    ): BookingProcessResponse = TODO()

    fun reject(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse = TODO()

    fun cancelApproval(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse = TODO()

    fun extend(
        adminId: UUID,
        bookingIds: List<UUID>,
        holdExpiresAt: OffsetDateTime,
    ): BookingProcessResponse = TODO()
}
