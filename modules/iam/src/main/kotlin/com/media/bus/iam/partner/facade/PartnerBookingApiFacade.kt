package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.*
import com.media.bus.iam.port.dto.booking.BookingBoardStop
import java.time.LocalDate
import java.util.*

/** 파트너 API Facade. 회사는 로그인한 회원에서 정한다 */
class PartnerBookingApiFacade {

    fun getMe(memberId: UUID): PartnerMe = TODO()

    /** startDate가 오늘(한국 날짜)보다 앞이거나 contractMonths가 1~60이 아니면 400이다 */
    fun findStops(
        memberId: UUID,
        keyword: String?,
        startDate: LocalDate,
        contractMonths: Int?,
        page: Int,
        size: Int,
    ): PageResult<PartnerStop> = TODO()

    /** 9자리 정류장 ID나 4·5자리 번호(4자리는 앞에 0을 채움)와 정확히 맞는 부킹 가능 정류장. 없으면 빈 목록, 형식이 틀리면 400이다 */
    fun checkStop(
        memberId: UUID,
        code: String,
        startDate: LocalDate,
        contractMonths: Int?,
    ): List<PartnerStop> = TODO()

    fun findBoard(
        memberId: UUID,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardStop> = TODO()

    /** 구역과 상관없이 신청한다. 결과는 요청 순서다 */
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
