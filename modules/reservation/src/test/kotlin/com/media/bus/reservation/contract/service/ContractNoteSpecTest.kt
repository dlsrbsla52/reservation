package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.math.BigDecimal
import java.util.*

/** 관리자가 적은 계약 메모가 계약에 남는지 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("계약 메모 저장")
class ContractNoteSpecTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    /** 정류장에 저장된 계약들의 메모 */
    private fun notesOn(stop: StopInfo): List<String?> =
        env.tx { ContractTable.selectAll().where { ContractTable.stopId eq stop.id }.map { it[ContractTable.note] } }

    private fun createContract(note: String?): StopInfo = env.stop().also {
        env.contracts.createContract(env.contractRequest(it, today(), today().plusDays(365)).copy(note = note))
    }

    @Test
    fun `관리자가 계약을 만들 때 적은 메모가 계약에 저장된다`() {
        val stop = createContract("테스트 메모")

        assertThat(notesOn(stop)).isEqualTo(listOf("테스트 메모"))
    }

    @Test
    fun `메모 없이 계약을 만들면 메모는 null이다`() {
        val stop = createContract(null)

        assertThat(notesOn(stop)).isEqualTo(listOf(null))
    }

    @Test
    fun `예약을 계약으로 전환할 때 적은 메모가 새 계약에 저장된다`() {
        val stop = env.stop()
        val reservationId = env.reserved(UUID.randomUUID(), stop)
        env.reservations.updateReservationStatus(reservationId, ReservationStatus.CONSULTING, "상담 메모")

        env.reservations.completeReservationToContract(
            reservationId,
            CompleteToContractRequest(
                contractName = "테스트 계약",
                totalAmount = BigDecimal("1000"),
                payAmount = null,
                paymentCycle = PaymentCycle.MONTHLY,
                paymentMethod = PaymentMethod.BANK_TRANSFER,
                contractStartDate = today().kst(),
                contractEndDate = today().plusDays(365).kst(),
                note = "전환 메모",
            ),
        )

        assertThat(notesOn(stop)).isEqualTo(listOf("전환 메모"))
    }
}
