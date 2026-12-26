package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.*
import java.time.LocalDate
import java.util.*

/** 파트너 화면이 쓰는 reservation 모듈 포트. 모든 함수가 회사를 받는다 */
interface ReservationPartnerPort {

    /** 정류장마다 선착순으로 잡는다. 실패는 예외가 아니라 정류장별 결과로 돌아온다. */
    fun create(command: PartnerBookingCreateCommand): PartnerBookingCreateInfo

    /** 요청한 정류장은 모두 맵에 있다. 빈 입력이면 빈 맵. 개월 수가 있으면 [시작일, 시작일 + 개월 수)와 겹치는 계약만 BOOKED로 본다. */
    fun findSlotStates(
        stopIds: Collection<UUID>,
        startDate: LocalDate,
        agencyId: UUID,
        contractMonths: Int?,
    ): Map<UUID, StopSlotStateInfo>

    /** 지금 잡혀 있거나 계약이 끝나지 않은 모든 정류장을 최신순으로 조회한다. 회사는 우리 것인지 표시하는 데만 쓴다. */
    fun findBoard(
        keyword: String?,
        agencyId: UUID,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardStop>

    /** 회사의 부킹을 최신순으로 조회한다. status가 부킹 상태 이름이 아니면 400. */
    fun findBookings(
        agencyId: UUID,
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo>

    /** 부킹 상세. 다른 회사의 부킹이거나 없으면 404(R0017). */
    fun findBooking(agencyId: UUID, bookingId: UUID): PartnerBookingDetailInfo

    /** 승인 전 부킹을 취소한다. 다른 회사의 부킹이면 404(R0017), 승인 전이 아니면 400(R0004). */
    fun cancel(
        agencyId: UUID,
        requesterId: UUID,
        bookingId: UUID,
    )

    /** 직원이 마지막 신청에 쓴 담당자. 신청한 적이 없으면 null. 같은 회사의 다른 직원 것은 주지 않는다. */
    fun findLastContact(agencyId: UUID, requesterId: UUID): PartnerBookingContactInfo?

    /** 회사의 동시 부킹 한도와 지금 쓰는 수. */
    fun findQuota(agencyId: UUID): BookingQuotaInfo
}
