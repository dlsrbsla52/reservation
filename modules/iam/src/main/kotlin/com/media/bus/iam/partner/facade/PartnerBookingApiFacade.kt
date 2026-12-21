package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.*
import com.media.bus.iam.port.dto.booking.BookingBoardStop
import java.time.LocalDate
import java.util.*

/** 파트너 API Facade. 회사는 로그인한 회원에서 정한다 */
class PartnerBookingApiFacade {

    fun getMe(memberId: UUID): PartnerMe = TODO()

    /** startDate가 오늘(한국 날짜)보다 앞이면 400이다 */
    fun findStops(
        memberId: UUID,
        keyword: String?,
        startDate: LocalDate,
        page: Int,
        size: Int,
    ): PageResult<PartnerStop> = TODO()

    fun findBoard(
        memberId: UUID,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardStop> = TODO()

    /** 구역 밖 정류장은 A0057로 실패시키고 나머지만 신청한다. 결과는 요청 순서다 */
    fun create(memberId: UUID, request: CreatePartnerBookingRequest): PartnerBookingCreateResponse = TODO()

    fun findBookings(
        memberId: UUID,
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBooking> = TODO()

    fun findBooking(memberId: UUID, bookingId: UUID): PartnerBookingDetail = TODO()

    fun cancel(memberId: UUID, bookingId: UUID): Unit = TODO()
}
