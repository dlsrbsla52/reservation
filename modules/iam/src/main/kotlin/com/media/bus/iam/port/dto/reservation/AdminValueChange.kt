package com.media.bus.iam.port.dto.reservation

/** 관리자가 바꾼 예약·계약의 변경 전후 값 (`ReservationAdminPort`·`ContractAdminPort`·`PartnerBookingAdminPort` 응답) */
data class AdminValueChange(
    val before: Map<String, String?>,
    val after: Map<String, String?>,
)
