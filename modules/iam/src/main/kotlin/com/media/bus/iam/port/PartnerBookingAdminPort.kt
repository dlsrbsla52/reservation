package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.BookingApprovalCommand
import com.media.bus.iam.port.dto.booking.BookingApprovalOutcome
import com.media.bus.iam.port.dto.booking.BookingApprovalUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingApprovalUpdateOutcome
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.booking.PartnerBookingSettingInfo
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import java.time.OffsetDateTime
import java.util.*

/** 최고 관리자의 부킹 관리가 쓰는 reservation 모듈 포트. 승인은 묶음 전체로, 반려·가부킹 취소·기한 변경은 한 건씩 처리한다 */
interface PartnerBookingAdminPort {

    /** 모든 회사의 부킹을 최신순으로 조회한다. status가 부킹 상태 이름이 아니면 400. */
    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo>

    /** 부킹 상세. 회원 예약이거나 없으면 404(R0017). */
    fun findBooking(bookingId: UUID): PartnerBookingDetailInfo

    /** 부킹들을 한 번에 조회한다. 없는 것은 빠진다. 승인 전에 거래 중지·구역·등급을 확인하는 데 쓴다. */
    fun findBookingsByIds(bookingIds: Collection<UUID>): List<PartnerBookingInfo>

    /** 저장하지 않고 승인과 같은 확인을 한다. 입력이 어긋나면 400, 회사가 섞이면 400(R0021), 대상이 없으면 404(R0018), 사용 중지면 409(R0019). */
    fun checkApproval(command: BookingApprovalCommand): BookingApprovalOutcome

    /** 모두 승인하거나 하나도 승인하지 않는다. 요청 전체의 오류는 checkApproval과 같다. */
    fun approve(adminId: UUID, command: BookingApprovalCommand): BookingApprovalOutcome

    /** 가부킹 완료의 기간과 대상을 새 그룹으로 고친다. 회사가 섞이면 400(R0021), 대상을 바꿀 때만 R0018·R0019. */
    fun updateApproval(adminId: UUID, command: BookingApprovalUpdateCommand): BookingApprovalUpdateOutcome

    /** 반려한다. 가부킹 신청이 아니면 400(R0006). */
    fun reject(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange

    /** 가부킹을 취소한다. 가부킹 완료가 아니면 400(R0006). */
    fun cancelApproval(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange

    /** 만료 일시를 바꾼다. null이면 만료 없음. 과거면 400(R0011), 신청·완료가 아니면 400(R0006), 회원 예약이면 404(R0017). */
    fun changeHold(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime?,
    ): AdminValueChange

    /** 설정을 조회한다. 저장한 적이 없으면 만료 없음이다. */
    fun findSetting(): PartnerBookingSettingInfo

    /** 기본 유지 기간을 바꾼다. null이면 만료 없음, 1~365가 아니면 400. 앞뒤 값의 키는 defaultHoldDays다. */
    fun updateSetting(adminId: UUID, defaultHoldDays: Int?): AdminValueChange
}
