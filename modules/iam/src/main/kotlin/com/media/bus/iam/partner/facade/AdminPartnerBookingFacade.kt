package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.AdminBookingConfirmation
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.BookingConfirmResponse
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.partner.dto.ChangePartnerBookingHoldRequest
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.dto.PartnerBookingSetting
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmNotesRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingSettingRequest
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import java.util.*

/** 부킹 관리 Facade. 확정·확정 정보 수정은 묶음 전체로 처리하고 감사 로그를 한 줄 남긴다. 승인·반려·가부킹 취소·되돌리기·기한 변경은 한 건씩 처리한다 */
class AdminPartnerBookingFacade {

    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<AdminPartnerBooking> = TODO()

    fun findBooking(bookingId: UUID): AdminPartnerBookingDetail = TODO()

    /** 건마다 거래 중지(A0063)·등급(R0015)을 보고 승인한다. 성공한 건마다 감사 로그를 남긴다 */
    fun approve(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String?,
    ): BookingProcessResponse = TODO()

    /** 정류장 값과 단가를 채우고 거래 중지를 확인해 reservation의 미리 확인과 합친다. 아무것도 저장하지 않는다 */
    fun checkConfirm(request: ConfirmPartnerBookingsRequest): BookingConfirmResponse = TODO()

    /** 거래 중지에 걸린 건이 없을 때만 reservation에 확정을 맡기고, 걸리면 미리 확인과 합쳐 confirmed=false로 돌려준다 */
    fun confirm(adminId: UUID, request: ConfirmPartnerBookingsRequest): BookingConfirmResponse = TODO()

    /** 계약 겹침만 다시 본다. 거래 중지·등급·단가는 보지 않는다 */
    fun updateConfirm(adminId: UUID, request: UpdatePartnerBookingConfirmRequest): BookingConfirmResponse = TODO()

    /** 확정을 가부킹 완료로 되돌린다. 성공한 건마다 감사 로그를 남긴다 */
    fun revertConfirm(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse = TODO()

    /** 글자 칸 넷을 바꾸고 바뀐 칸 이름만 감사 로그에 남긴다 */
    fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        request: UpdatePartnerBookingConfirmNotesRequest,
    ): AdminBookingConfirmation = TODO()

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

    /** noExpiry와 holdExpiresAt이 둘 다 있거나 둘 다 없으면 400이다 */
    fun changeHold(adminId: UUID, request: ChangePartnerBookingHoldRequest): BookingProcessResponse = TODO()

    fun findSetting(): PartnerBookingSetting = TODO()

    /** noExpiry와 defaultHoldDays가 둘 다 있거나 둘 다 없으면 400이다. 앞뒤 일수를 감사 로그에 남긴다 */
    fun updateSetting(adminId: UUID, request: UpdatePartnerBookingSettingRequest): PartnerBookingSetting = TODO()
}
