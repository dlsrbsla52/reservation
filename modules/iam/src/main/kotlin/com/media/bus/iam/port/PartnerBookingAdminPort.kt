package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import java.time.OffsetDateTime
import java.util.*

/** 최고 관리자의 부킹 관리가 쓰는 reservation 모듈 포트. 한 번에 한 건씩 처리하고 실패는 예외로 알린다 */
interface PartnerBookingAdminPort {

    /** 모든 회사의 부킹을 최신순으로 조회한다. status가 부킹 상태 이름이 아니면 400. */
    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo>

    /** 부킹 상세. 회원 예약이거나 없으면 404(R0017). */
    fun findBooking(bookingId: UUID): PartnerBookingDetailInfo

    /** 부킹들을 한 번에 조회한다. 없는 것은 빠진다. 승인 전에 구역과 등급을 확인하는 데 쓴다. */
    fun findBookingsByIds(bookingIds: Collection<UUID>): List<PartnerBookingInfo>

    /** 승인한다. 승인 전이 아니면 400(R0006), 희망 시작일과 오늘 중 늦은 날 뒤에 끝나는 계약이 있으면 409(R0008). */
    fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): AdminValueChange

    /** 반려한다. 승인 전이 아니면 400(R0006). */
    fun reject(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange

    /** 확정을 취소한다. 확정이 아니면 400(R0006). */
    fun cancelApproval(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange

    /** 기한을 미룬다. 확정이 아니면 400(R0006), 지금 만료 일시보다 뒤가 아니면 400(R0011). */
    fun extend(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime,
    ): AdminValueChange
}
