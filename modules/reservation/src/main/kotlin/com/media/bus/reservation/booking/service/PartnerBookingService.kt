package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.lock.BookingLockRepository
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.repository.ReservationRepository

/** 파트너 부킹의 트랜잭션 경계. 함수는 구현하는 쪽이 정하고 테스트는 PartnerBookingFacade로만 한다 */
class PartnerBookingService(
    private val reservationRepository: ReservationRepository,
    private val partnerBookingRepository: PartnerBookingRepository,
    private val contractService: ContractService,
    private val bookingLockRepository: BookingLockRepository,
    private val holdProperties: HoldProperties,
)
