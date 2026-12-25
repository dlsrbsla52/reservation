package com.media.bus.app.adapter

import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmationInfo
import com.media.bus.iam.port.dto.booking.BookingHistoryInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.BookingHistoryView
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.PartnerBookingView

/** 파트너 부킹을 iam 포트 값으로 옮긴다. 파트너 화면과 부킹 관리 어댑터가 함께 쓴다 */
internal fun PartnerBookingView.toBookingInfo() = PartnerBookingInfo(
    bookingId = bookingId,
    bookingGroupId = bookingGroupId,
    agencyId = agencyId,
    requesterId = requesterId,
    stopId = stopId,
    arsNo = arsNo,
    stopName = stopName,
    status = status.name,
    desiredStartDate = desiredStartDate,
    contractMonths = contractMonths,
    advertiserName = advertiserName,
    contactName = contactName,
    contactPhone = contactPhone,
    contactEmail = contactEmail,
    memo = memo,
    createdAt = createdAt,
    holdExpiresAt = holdExpiresAt,
    decisionReason = decisionReason,
    confirmation = confirmation?.toConfirmationInfo(),
)

/** 확정 정보를 iam 포트 값으로 옮긴다. enum은 이름 문자열이다 */
internal fun BookingConfirmationView.toConfirmationInfo() = BookingConfirmationInfo(
    groupId = groupId,
    contractTargetId = contractTargetId,
    contractTargetName = contractTargetName,
    bookingDate = bookingDate,
    contractStartDate = contractStartDate,
    contractEndDate = contractEndDate,
    paymentType = paymentType.name,
    standardStopId = standardStopId,
    arsNo = arsNo,
    stopName = stopName,
    grade = grade,
    unitPrice = unitPrice,
    unitPriceSource = unitPriceSource.name,
    regionName = regionName,
    notes = BookingConfirmNotesInfo(
        creativeNote = notes.creativeNote,
        reportNote = notes.reportNote,
        replacementNote = notes.replacementNote,
        note = notes.note,
    ),
)

/** 확정 줄의 글자 칸 넷을 reservation 입력으로 옮긴다. 확정과 글자 칸 수정이 함께 쓴다 */
internal fun BookingConfirmNotesInfo.toConfirmNotes() = ConfirmNotes(
    creativeNote = creativeNote,
    reportNote = reportNote,
    replacementNote = replacementNote,
    note = note,
)

/** 부킹 이력 한 줄을 iam 포트 값으로 옮긴다 */
internal fun BookingHistoryView.toHistoryInfo() = BookingHistoryInfo(
    action = action.name,
    fromStatus = fromStatus?.name,
    toStatus = toStatus.name,
    reason = reason,
    holdExpiresAt = holdExpiresAt,
    actorType = actorType.name,
    actorId = actorId,
    createdAt = createdAt,
)
