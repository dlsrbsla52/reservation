package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ExistingSaleTestEnv
import com.media.bus.reservation.support.KST
import com.media.bus.reservation.support.kst
import com.media.bus.reservation.support.today
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

/** 기존 판매분을 계약으로 넣는 규칙. 동시에 넣는 경우와 changelog는 ExistingSalePostgresIT가 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("기존 판매분 넣기")
class ExistingSaleImportSpecTest {

    private val env = ExistingSaleTestEnv.h2()
    private val endDate = today().plusDays(30)

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `넣은 계약은 넣은 날 0시에 시작해 종료일 23시 59분 59초에 끝나고 회원과 담당자가 없는 0원 납부 완료의 기존 판매분이다`() {
        val stop = env.stop()

        val result = env.existingSales.importAll(listOf(env.row(stop, endDate))).single()

        assertThat(result.stopId).isEqualTo(stop.id)
        assertThat(result.outcome).isEqualTo(ExistingSaleOutcome.CREATED)
        assertThat(result.hasActiveBooking).isFalse()
        val saved = env.contractsOn(stop).single()
        assertThat(result.contractId).isEqualTo(saved.id)
        assertThat(saved.start).isAtSameInstantAs(today().kst())
        assertThat(saved.end).isAtSameInstantAs(endOf(endDate))
        assertThat(saved.status).isEqualTo(ContractStatus.ACTIVE)
        assertThat(saved.origin).isEqualTo(ContractOrigin.EXISTING_SALE)
        assertThat(saved.contractName).isEqualTo("기존 판매분 — ${stop.stopName}")
        assertThat(saved.slotNo).isEqualTo(StopSlot.DEFAULT_NO)
        assertThat(listOf(saved.memberId, saved.managerId)).containsOnlyNulls()
        assertThat(saved.totalAmount).isEqualByComparingTo(BigDecimal.ZERO)
        assertThat(saved.paidAmount).isEqualByComparingTo(BigDecimal.ZERO)
        assertThat(listOf(saved.paymentCycle, saved.paymentMethod, saved.paymentStatus))
            .containsExactly(PaymentCycle.MONTHLY, PaymentMethod.BANK_TRANSFER, PaymentStatus.PAID)
    }

    @Test
    fun `일반 계약은 출처가 NORMAL로 저장된다`() {
        val stop = env.stop()

        env.contractService.createContract(stop, normalContract(stop))

        assertThat(env.contractsOn(stop).single().origin).isEqualTo(ContractOrigin.NORMAL)
    }

    @Test
    fun `넣은 날이나 종료일에 시작하는 회원 예약은 R0008로 막히고 종료 다음 날에 시작하는 예약은 된다`() {
        val stop = env.stop()
        val end = today().plusDays(10)
        assertThat(env.existingSales.importAll(listOf(env.row(stop, end))).single().outcome).isEqualTo(ExistingSaleOutcome.CREATED)

        val blocked = listOf(today(), end).map { env.reserve(stop, it) }
        val allowed = env.reserve(stop, end.plusDays(1))

        assertThat(blocked.map { it.success to it.errorCode }).hasSize(2).containsOnly(false to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(allowed.success).describedAs(allowed.errorCode).isTrue()
    }

    @Test
    fun `넣은 날이나 종료일에 시작하는 파트너 신청은 R0016으로 막히고 종료 다음 날에 시작하는 신청은 된다`() {
        val stop = env.stop()
        val end = today().plusDays(10)
        assertThat(env.existingSales.importAll(listOf(env.row(stop, end))).single().outcome).isEqualTo(ExistingSaleOutcome.CREATED)

        val blocked = listOf(today(), end).map { env.applyPartner(stop, it) }
        val allowed = env.applyPartner(stop, end.plusDays(1))

        assertThat(blocked.map { it.success to it.errorCode }).hasSize(2).containsOnly(false to ReservationResult.STOP_ALREADY_BOOKED.code)
        assertThat(allowed.success).describedAs(allowed.errorCode).isTrue()
    }

    @Test
    fun `결과는 요청 순서이고 넣을 수 있는 줄만 넣으며 계약 ID는 넣은 줄에만 있다`() {
        val ended = env.stop()
        val first = env.stop()
        val sold = env.stop()
        val second = env.stop()
        env.insertContract(sold, today().kst(), today().plusDays(60).kst())
        val rows = listOf(env.row(ended, today().minusDays(1)), env.row(first, endDate), env.row(sold, endDate), env.row(second, endDate))

        val results = env.existingSales.importAll(rows)

        assertThat(results.map { it.stopId }).containsExactly(ended.id, first.id, sold.id, second.id)
        assertThat(results.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.ENDED,
            ExistingSaleOutcome.CREATED,
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.CREATED,
        )
        assertThat(listOf(ended, first, sold, second).map { env.contractsOn(it).size }).containsExactly(0, 1, 1, 1)
        assertThat(results.map { it.contractId })
            .containsExactly(null, env.contractsOn(first).single().id, null, env.contractsOn(second).single().id)
        assertThat(env.contractsOn(sold).single().origin).isEqualTo(ContractOrigin.NORMAL)
    }

    @Test
    fun `종료일이 어제면 ENDED로 넣지 않고 오늘이면 오늘 하루를 넣는다`() {
        val yesterday = env.stop()
        val lastDay = env.stop()
        val rows = listOf(env.row(yesterday, today().minusDays(1)), env.row(lastDay, today()))

        val preview = env.existingSales.preview(rows)
        val imported = env.existingSales.importAll(rows)

        assertThat(preview.map { it.outcome }).containsExactly(ExistingSaleOutcome.ENDED, ExistingSaleOutcome.READY)
        assertThat(imported.map { it.outcome }).containsExactly(ExistingSaleOutcome.ENDED, ExistingSaleOutcome.CREATED)
        assertThat(env.contractsOn(yesterday)).isEmpty()
        val saved = env.contractsOn(lastDay).single()
        assertThat(saved.start).isAtSameInstantAs(today().kst())
        assertThat(saved.end).isAtSameInstantAs(endOf(today()))
    }

    @Test
    fun `기간이 겹치는 점유 계약이 있으면 ALREADY_SOLD이고 맞닿은 계약과 취소된 계약은 겹치지 않는다`() {
        val running = env.stop().also { env.insertContract(it, today().minusDays(30).kst(), today().plusDays(1).kst()) }
        val startsOnLastDay = env.stop().also { env.insertContract(it, endDate.kst(), endDate.plusDays(30).kst(), ContractStatus.PENDING) }
        val endedBefore = env.stop().also { env.insertContract(it, today().minusDays(30).kst(), today().kst()) }
        val startsAfter = env.stop().also { env.insertContract(it, endDate.plusDays(1).kst(), endDate.plusDays(30).kst()) }
        val cancelled = env.stop().also { env.insertContract(it, today().kst(), endDate.plusDays(1).kst(), ContractStatus.CANCELLED) }
        val stops = listOf(running, startsOnLastDay, endedBefore, startsAfter, cancelled)

        val preview = env.existingSales.preview(stops.map { env.row(it, endDate) })
        val imported = env.existingSales.importAll(stops.map { env.row(it, endDate) })

        assertThat(preview.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.READY,
            ExistingSaleOutcome.READY,
            ExistingSaleOutcome.READY,
        )
        assertThat(imported.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.CREATED,
            ExistingSaleOutcome.CREATED,
            ExistingSaleOutcome.CREATED,
        )
        assertThat(stops.map { stop -> env.contractsOn(stop).count { it.origin == ContractOrigin.EXISTING_SALE } })
            .containsExactly(0, 0, 1, 1, 1)
    }

    @Test
    fun `같은 줄을 두 번 넣으면 두 번째는 모두 ALREADY_SOLD이고 계약은 정류장마다 하나다`() {
        val stops = List(3) { env.stop() }
        val rows = stops.map { env.row(it, endDate) }

        val first = env.existingSales.importAll(rows)
        val second = env.existingSales.importAll(rows)

        assertThat(first.map { it.outcome }).hasSize(3).containsOnly(ExistingSaleOutcome.CREATED)
        assertThat(second.map { it.outcome }).hasSize(3).containsOnly(ExistingSaleOutcome.ALREADY_SOLD)
        assertThat(second.map { it.contractId }).containsOnlyNulls()
        assertThat(stops.map { env.contractsOn(it).size }).containsExactly(1, 1, 1)
    }

    @Test
    fun `나눠 보낸 묶음에 앞 묶음의 정류장이 다시 나오면 종료일이 달라도 ALREADY_SOLD로 걸러진다`() {
        val (former, repeated, latter) = List(3) { env.stop() }
        env.existingSales.importAll(listOf(env.row(former, endDate), env.row(repeated, endDate)))

        val next = env.existingSales.importAll(listOf(env.row(repeated, endDate.plusDays(5)), env.row(latter, endDate)))

        assertThat(next.map { it.outcome }).containsExactly(ExistingSaleOutcome.ALREADY_SOLD, ExistingSaleOutcome.CREATED)
        assertThat(listOf(former, repeated, latter).map { env.contractsOn(it).size }).containsExactly(1, 1, 1)
    }

    @Test
    fun `회원 예약이나 파트너 부킹이 잡힌 정류장도 넣고 hasActiveBooking이 참이며 잡힌 것은 그대로 둔다`() {
        val booked = listOf(
            ReservationStatus.PENDING to BookingChannel.MEMBER,
            ReservationStatus.CONSULTING to BookingChannel.MEMBER,
            ReservationStatus.PENDING to BookingChannel.PARTNER,
            ReservationStatus.APPROVED to BookingChannel.PARTNER,
        ).map { (status, channel) -> env.stop().let { it to env.insertBooking(it, status, channel) } }
        val rows = booked.map { (stop, _) -> env.row(stop, endDate) }

        val preview = env.existingSales.preview(rows)
        val imported = env.existingSales.importAll(rows)

        assertThat(preview.map { it.outcome to it.hasActiveBooking }).hasSize(4).containsOnly(ExistingSaleOutcome.READY to true)
        assertThat(imported.map { it.outcome to it.hasActiveBooking }).hasSize(4).containsOnly(ExistingSaleOutcome.CREATED to true)
        assertThat(booked.map { (stop, _) -> env.contractsOn(stop).size }).containsExactly(1, 1, 1, 1)
        assertThat(booked.map { (_, id) -> env.bookingStatus(id) }).containsExactly(
            ReservationStatus.PENDING,
            ReservationStatus.CONSULTING,
            ReservationStatus.PENDING,
            ReservationStatus.APPROVED,
        )
    }

    @Test
    fun `끝난 예약과 부킹만 있거나 아무것도 없는 정류장은 hasActiveBooking이 거짓이다`() {
        val stops = listOf(
            env.stop().also { env.insertBooking(it, ReservationStatus.CANCELLED, BookingChannel.MEMBER) },
            env.stop().also { env.insertBooking(it, ReservationStatus.EXPIRED, BookingChannel.MEMBER) },
            env.stop().also { env.insertBooking(it, ReservationStatus.REJECTED, BookingChannel.PARTNER) },
            env.stop().also { env.insertBooking(it, ReservationStatus.EXPIRED, BookingChannel.PARTNER) },
            env.stop(),
        )

        val imported = env.existingSales.importAll(stops.map { env.row(it, endDate) })

        assertThat(imported.map { it.outcome to it.hasActiveBooking }).hasSize(5).containsOnly(ExistingSaleOutcome.CREATED to false)
    }

    @Test
    fun `미리보기는 계약과 계약 상세를 저장하지 않고 계약 ID를 주지 않는다`() {
        val fresh = env.stop()
        val booked = env.stop().also { env.insertBooking(it, ReservationStatus.PENDING, BookingChannel.MEMBER) }
        val before = env.contractRowCounts()

        val results = env.existingSales.preview(listOf(env.row(fresh, endDate), env.row(booked, endDate)))

        assertThat(results.map { it.outcome }).containsExactly(ExistingSaleOutcome.READY, ExistingSaleOutcome.READY)
        assertThat(results.map { it.contractId }).containsOnlyNulls()
        assertThat(env.contractRowCounts()).isEqualTo(before)
        assertThat(env.existingSales.importAll(listOf(env.row(fresh, endDate))).single().outcome).isEqualTo(ExistingSaleOutcome.CREATED)
    }

    private fun endOf(date: LocalDate): OffsetDateTime = date.atTime(23, 59, 59).atZone(KST).toOffsetDateTime()

    private fun normalContract(stop: StopInfo) = CreateContractRequest(
        stopId = stop.id,
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        memberId = null,
        note = null,
        contractStartDate = today().plusDays(400).kst(),
        contractEndDate = today().plusDays(500).kst(),
    )
}
