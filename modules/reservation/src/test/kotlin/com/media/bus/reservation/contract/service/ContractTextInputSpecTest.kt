package com.media.bus.reservation.contract.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.util.*

/** 계약 직접 등록과 예약의 계약 전환이 받는 계약명과 메모의 규칙 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("계약명과 메모의 입력 규칙")
class ContractTextInputSpecTest {

    /** 글자 사이에 NUL 문자를 넣는 자리 */
    enum class NulPosition(
        val text: String,
    ) {
        FIRST("\u0000테스트"),
        MIDDLE("테스\u0000트"),
        LAST("테스트\u0000"),
    }

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    private fun createRequest(stop: StopInfo): CreateContractRequest = env.contractRequest(stop, today(), today().plusDays(365))

    private val completeRequest = CompleteToContractRequest(
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
        note = null,
    )

    /** 상담 중인 회원 예약을 만든다 */
    private fun consulting(stop: StopInfo): UUID = env.reserved(UUID.randomUUID(), stop).also {
        env.reservations.updateReservationStatus(it, ReservationStatus.CONSULTING, null)
    }

    private fun notesOn(stop: StopInfo): List<String?> =
        env.tx { ContractTable.selectAll().where { ContractTable.stopId eq stop.id }.map { it[ContractTable.note] } }

    private fun assertCreateRejected(change: (CreateContractRequest) -> CreateContractRequest) {
        val stop = env.stop()

        assertRejected(CommonResult.VALIDATION_FAIL) { env.contracts.createContract(change(createRequest(stop))) }

        assertThat(env.contractCountOn(stop)).isZero()
    }

    private fun assertCompleteRejected(request: CompleteToContractRequest) {
        val stop = env.stop()
        val id = consulting(stop)
        val consultations = env.consultationsOf(id)

        env.assertRejectedWithoutChange(id, CommonResult.VALIDATION_FAIL) { env.reservations.completeReservationToContract(id, request) }

        assertThat(env.contractCountOn(stop)).isZero()
        assertThat(env.consultationsOf(id)).containsExactlyInAnyOrderElementsOf(consultations)
    }

    @Test
    fun `직접 등록의 메모가 1001자면 00260이고 계약이 저장되지 않는다`() {
        assertCreateRejected { it.copy(note = "가".repeat(1001)) }
    }

    @Test
    fun `직접 등록의 메모는 1000자까지 저장된다`() {
        val stop = env.stop()
        val note = "가".repeat(1000)

        env.contracts.createContract(createRequest(stop).copy(note = note))

        assertThat(notesOn(stop)).isEqualTo(listOf(note))
    }

    @ParameterizedTest
    @EnumSource(NulPosition::class)
    fun `직접 등록의 메모나 계약명에 NUL 문자가 있으면 00260이고 계약이 저장되지 않는다`(position: NulPosition) {
        assertCreateRejected { it.copy(note = position.text) }
        assertCreateRejected { it.copy(contractName = position.text) }
    }

    @ParameterizedTest
    @EnumSource(NulPosition::class)
    fun `계약 전환의 메모나 계약명에 NUL 문자가 있으면 00260이고 예약은 상담 중 그대로다`(position: NulPosition) {
        assertCompleteRejected(completeRequest.copy(note = position.text))
        assertCompleteRejected(completeRequest.copy(contractName = position.text))
    }

    @Test
    fun `줄바꿈이 든 메모와 null 메모는 직접 등록과 계약 전환에서 그대로 저장된다`() {
        listOf("첫 줄\n둘째 줄\r\n셋째 줄", null).forEach { note ->
            val created = env.stop()
            val converted = env.stop()
            val reservationId = consulting(converted)

            env.contracts.createContract(createRequest(created).copy(note = note))
            env.reservations.completeReservationToContract(reservationId, completeRequest.copy(note = note))

            assertThat(notesOn(created)).isEqualTo(listOf(note))
            assertThat(notesOn(converted)).isEqualTo(listOf(note))
            assertThat(env.saved(reservationId).status).isEqualTo(ReservationStatus.COMPLETED)
        }
    }
}
