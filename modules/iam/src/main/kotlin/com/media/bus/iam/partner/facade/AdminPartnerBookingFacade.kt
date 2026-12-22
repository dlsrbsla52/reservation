package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.ApprovePartnerBookingsRequest
import com.media.bus.iam.partner.dto.BookingApprovalResponse
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.partner.dto.ChangePartnerBookingHoldRequest
import com.media.bus.iam.partner.dto.PartnerBookingSetting
import com.media.bus.iam.partner.dto.UpdatePartnerBookingApprovalRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingSettingRequest
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import java.util.*

/** 부킹 관리 Facade. 승인·승인 정보 수정은 묶음 전체로 처리하고 감사 로그를 한 줄 남긴다. 반려·가부킹 취소·기한 변경은 한 건씩 처리한다 */
class AdminPartnerBookingFacade {

    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<AdminPartnerBooking> = TODO()

    fun findBooking(bookingId: UUID): AdminPartnerBookingDetail = TODO()

    /** 거래 중지·구역·등급을 확인하고 reservation의 미리 확인과 합친다. 아무것도 저장하지 않는다 */
    fun checkApproval(request: ApprovePartnerBookingsRequest): BookingApprovalResponse = TODO()

    /** 거래 중지·구역·등급에 걸린 건이 없을 때만 reservation에 승인을 맡기고, 걸리면 미리 확인과 합쳐 approved=false로 돌려준다 */
    fun approve(adminId: UUID, request: ApprovePartnerBookingsRequest): BookingApprovalResponse = TODO()

    /** 계약 겹침만 다시 본다. 거래 중지·구역·등급은 보지 않는다 */
    fun updateApproval(adminId: UUID, request: UpdatePartnerBookingApprovalRequest): BookingApprovalResponse = TODO()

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
