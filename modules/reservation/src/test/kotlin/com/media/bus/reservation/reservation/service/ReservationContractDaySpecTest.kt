package com.media.bus.reservation.reservation.service

import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.time.OffsetDateTime
import java.util.*

/** 회원 예약은 희망일 하루(한국 시각)와 겹치는 점유 계약이 있으면 거절한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("희망일의 계약 중 확인")
class ReservationContractDaySpecTest {

    private val env = BookingTestEnv.h2()
    private val day = today().plusDays(30)
    private val dayStart = day.kst()
    private val nextDayStart = day.plusDays(1).kst()

    @AfterAll
    fun tearDown() = env.close()

    private fun contracted(
        start: OffsetDateTime,
        end: OffsetDateTime,
        status: ContractStatus = ContractStatus.ACTIVE,
    ): StopInfo = env.stop().also { env.insertContract(it, start, end, status) }

    private fun assertUnderContract(stop: StopInfo) {
        val item = env.reserve(UUID.randomUUID(), stop, day)

        assertThat(item.success to item.errorCode).isEqualTo(false to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.savedOn(stop)).isEmpty()
    }

    private fun assertReserved(stop: StopInfo) {
        val item = env.reserve(UUID.randomUUID(), stop, day)

        assertThat(item.success).describedAs(item.errorCode).isTrue()
        assertThat(env.savedOn(stop).map { it.id }).isEqualTo(listOf(item.reservationId))
    }

    @Test
    fun `희망일 10시에 시작하는 대기나 활성 계약이 있으면 R0008이다`() {
        ContractStatus.OCCUPYING.forEach { assertUnderContract(contracted(dayStart.plusHours(10), nextDayStart.plusDays(30), it)) }
    }

    @Test
    fun `희망일 23시 59분 59초에 시작하는 계약이 있으면 R0008이다`() {
        assertUnderContract(contracted(nextDayStart.minusSeconds(1), nextDayStart.plusDays(30)))
    }

    @Test
    fun `전날 시작해 희망일 0시 1초 뒤에 끝나는 계약이 있으면 R0008이다`() {
        assertUnderContract(contracted(dayStart.minusDays(1), dayStart.plusSeconds(1)))
    }

    @Test
    fun `희망일 안에서 시작하고 끝나는 계약이 있으면 R0008이다`() {
        assertUnderContract(contracted(dayStart.plusHours(10), dayStart.plusHours(11)))
    }

    @Test
    fun `희망일 0시 정각에 끝나는 계약은 예약을 막지 않는다`() {
        assertReserved(contracted(dayStart.minusDays(30), dayStart))
    }

    @Test
    fun `희망일 다음 날 0시에 시작하는 계약은 예약을 막지 않는다`() {
        assertReserved(contracted(nextDayStart, nextDayStart.plusDays(30)))
    }

    @Test
    fun `희망일 10시에 시작하는 계약이라도 광고면을 차지하지 않는 상태면 예약을 막지 않는다`() {
        (ContractStatus.entries - ContractStatus.OCCUPYING.toSet()).forEach {
            assertReserved(contracted(dayStart.plusHours(10), nextDayStart.plusDays(30), it))
        }
    }

    @Test
    fun `파트너 신청은 희망일 10시에 시작하는 계약이 있으면 R0016이고 부킹이 저장되지 않는다`() {
        val stop = contracted(dayStart.plusHours(10), nextDayStart.plusDays(30))

        env.applyOne(UUID.randomUUID(), stop, day).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop)).isEmpty()
    }
}
