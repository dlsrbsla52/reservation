package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.BookingConfirmCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesChangeInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.booking.PartnerBookingSettingInfo
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import java.time.OffsetDateTime
import java.util.*

/** 최고 관리자의 부킹 관리가 쓰는 reservation 모듈 포트. 확정과 확정 정보 수정은 묶음 전체로, 나머지는 한 건씩 처리한다 */
interface PartnerBookingAdminPort {

    /** 모든 회사의 부킹을 최신순으로 조회한다. status가 부킹 상태 이름이 아니면 400. */
    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo>

    /** 부킹 상세. 회원 예약이거나 없으면 404(R0017). */
    fun findBooking(bookingId: UUID): PartnerBookingDetailInfo

    /** 부킹들을 한 번에 조회한다. 없는 것은 빠진다. 승인·확정 전에 회사와 정류장을 확인하는 데 쓴다. */
    fun findBookingsByIds(bookingIds: Collection<UUID>): List<PartnerBookingInfo>

    /** 가부킹 신청 한 건을 승인한다. 가부킹 신청이 아니면 400(R0006), 사유가 500자를 넘으면 400. */
    fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): AdminValueChange

    /** 저장하지 않고 확정과 같은 확인을 한다. 입력이 어긋나면 400, 회사가 섞이면 400(R0021), 대상이 없으면 404(R0018), 사용 중지면 409(R0019). */
    fun checkConfirm(command: BookingConfirmCommand): BookingConfirmOutcome

    /** 모두 확정하거나 하나도 확정하지 않는다. 요청 전체의 오류는 checkConfirm과 같다. */
    fun confirm(adminId: UUID, command: BookingConfirmCommand): BookingConfirmOutcome

    /** 확정의 기간·대상·부킹일·납부 방식과 단가·지역을 새 그룹으로 고친다. 회사가 섞이면 400(R0021), 대상을 바꿀 때만 R0018·R0019. */
    fun updateConfirm(adminId: UUID, command: BookingConfirmUpdateCommand): BookingConfirmUpdateOutcome

    /** 확정을 가부킹 완료로 되돌린다. 확정이 아니면 400(R0006), 사유가 비었으면 400. */
    fun revertConfirm(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange

    /** 확정 줄의 글자 칸 넷을 바꾸고(null이면 비운다) 고친 뒤의 확정 정보를 함께 돌려준다. 확정이 아니면 400(R0006), 회원 예약이거나 없으면 404(R0017). */
    fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        notes: BookingConfirmNotesInfo,
    ): BookingConfirmNotesChangeInfo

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
