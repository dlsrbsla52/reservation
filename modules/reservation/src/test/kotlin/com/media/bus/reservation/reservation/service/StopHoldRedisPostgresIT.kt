package com.media.bus.reservation.reservation.service

import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.CreateReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.time.Duration
import java.time.OffsetDateTime
import java.util.*

/** Redis 게이트와 DB 제약을 함께 쓰는 선점 검증 (실제 PostgreSQL과 Valkey 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_REDIS_PORT", matches = ".+")
@Timeout(120)
@DisplayName("선점 게이트 PostgreSQL·Valkey 동시성 검증")
class StopHoldRedisPostgresIT {

    private val holdProperties = HoldProperties(gateTtl = Duration.ofSeconds(10), occupiedCacheTtl = Duration.ofSeconds(60))

    private lateinit var database: PostgresTestDatabase
    private lateinit var redisConnection: LettuceConnectionFactory
    private lateinit var redis: StringRedisTemplate
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        database = PostgresTestDatabase.create("RESERVATION", "stop_hold_redis", "db/changelog/reservation/db.changelog-master.xml")
        redisConnection = LettuceConnectionFactory("localhost", System.getenv("RESERVATION_IT_REDIS_PORT").toInt())
        redisConnection.afterPropertiesSet()
        redisConnection.start()
        redis = StringRedisTemplate(redisConnection)
        env = BookingTestEnv(
            DriverManagerDataSource(database.url, database.user, database.password),
            holdProperties,
            StopHoldGate(redis, holdProperties),
        )
    }

    @AfterAll
    fun tearDown() {
        env.close()
        redisConnection.destroy()
        database.close()
    }

    private fun keyOf(stop: StopInfo): String = StopHoldGate.keyOf(stop.id, StopSlot.DEFAULT_NO)

    private fun hasKey(stop: StopInfo): Boolean = redis.hasKey(keyOf(stop)) == true

    private fun principal(memberId: UUID) = MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)

    private fun reserveAll(memberId: UUID, stops: List<StopInfo>): CreateReservationResponse = env.reservations.createReservation(
        principal(memberId),
        CreateStopReservationRequest(stops.map { it.id }.toSet(), OffsetDateTime.now(KST), today().plusDays(30)),
    )

    private fun activeOn(stop: StopInfo): List<SavedBooking> = env.savedOn(stop).filter { it.status.holdsSlot }

    /** 회원 8명과 회사 8곳이 동시에 신청하면 하나만 성공하고 나머지는 이미 잡힌 정류장으로 끝나는지 확인한다 */
    private fun assertOnlyOneOfSixteenHolds(stop: StopInfo) {
        val members = List(8) { { env.reserve(UUID.randomUUID(), stop).errorCode } }
        val partners = List(8) { { env.applyOne(UUID.randomUUID(), stop).errorCode } }

        val codes = race(members + partners).map { it.getOrThrow() }

        assertThat(codes).hasSize(16)
        assertThat(codes.count { it == null }).describedAs("$codes").isEqualTo(1)
        assertThat(codes.filterNotNull()).isSubsetOf(
            ReservationResult.STOP_ALREADY_HELD.code,
            ReservationResult.STOP_ALREADY_BOOKED.code,
        )
        assertThat(activeOn(stop)).hasSize(1)
    }

    /** 만료 시각이 지났지만 정리되지 않았고, 점유 캐시는 시간이 지나 사라진 상태로 만든다 */
    private fun passHoldAndCache(bookingId: UUID, stop: StopInfo) {
        env.passHold(bookingId)
        redis.delete(keyOf(stop))
    }

    @Test
    fun `한 정류장에 회원과 파트너 16명이 동시에 신청하면 하나만 성공하고 진행 중인 줄은 하나다`() {
        repeat(3) {
            val stop = env.stop()

            assertOnlyOneOfSixteenHolds(stop)

            assertThat(env.savedOn(stop)).hasSize(1)
        }
    }

    @Test
    fun `만료 시각이 지난 회원 선점에 동시에 몰리면 하나만 넘겨받고 옛 예약의 만료 이력은 한 줄이다`() {
        val stop = env.stop()
        val expired = env.reserved(UUID.randomUUID(), stop)
        passHoldAndCache(expired, stop)

        assertOnlyOneOfSixteenHolds(stop)

        assertThat(env.saved(expired).status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(env.consultationsOf(expired).count { it == ReservationStatus.EXPIRED }).isEqualTo(1)
    }

    @Test
    fun `만료 시각이 지난 파트너 선점에 동시에 몰리면 하나만 넘겨받고 옛 부킹의 만료 이력은 한 줄이다`() {
        val stop = env.stop()
        val expired = env.book(UUID.randomUUID(), stop)
        passHoldAndCache(expired, stop)

        assertOnlyOneOfSixteenHolds(stop)

        assertThat(env.saved(expired).status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(env.historyOf(expired).count { it.action == BookingAction.EXPIRED }).isEqualTo(1)
    }

    @Test
    fun `파트너 부킹이 성공하면 Redis 키가 남고 취소하면 지워져 다른 회사가 바로 부킹한다`() {
        val stop = env.stop()
        val agencyId = UUID.randomUUID()
        val requesterId = UUID.randomUUID()
        val bookingId = env.book(agencyId, stop, requesterId)
        val heldAfterBooking = hasKey(stop)

        env.bookings.cancel(agencyId, requesterId, bookingId)
        val heldAfterCancel = hasKey(stop)

        assertThat(heldAfterBooking).isTrue()
        assertThat(heldAfterCancel).isFalse()
        env.applyOne(UUID.randomUUID(), stop).assertBooked()
    }

    @Test
    fun `회원 예약이 성공하면 Redis 키가 남고 취소하면 지워져 다른 회사가 바로 부킹한다`() {
        val stop = env.stop()
        val memberId = UUID.randomUUID()
        val reservationId = env.reserved(memberId, stop)
        val heldAfterReservation = hasKey(stop)

        env.reservations.cancelReservation(principal(memberId), reservationId)
        val heldAfterCancel = hasKey(stop)

        assertThat(heldAfterReservation).isTrue()
        assertThat(heldAfterCancel).isFalse()
        env.applyOne(UUID.randomUUID(), stop).assertBooked()
    }

    @Test
    fun `남이 Redis 키를 쥐었지만 DB는 빈 정류장에 파트너는 성공하고 회원은 R0007이며 남의 키 값은 그대로다`() {
        val partnerStop = env.stop()
        val memberStop = env.stop()
        listOf(partnerStop, memberStop).forEach { redis.opsForValue().set(keyOf(it), OTHER_TOKEN, Duration.ofSeconds(60)) }

        val booked = env.applyOne(UUID.randomUUID(), partnerStop)
        val blocked = env.reserve(UUID.randomUUID(), memberStop)

        booked.assertBooked()
        assertThat(blocked.success to blocked.errorCode).isEqualTo(false to ReservationResult.STOP_ALREADY_HELD.code)
        assertThat(env.savedOn(partnerStop).map { it.id }).isEqualTo(listOf(booked.bookingId))
        assertThat(env.savedOn(memberStop)).isEmpty()
        assertThat(listOf(partnerStop, memberStop).map { redis.opsForValue().get(keyOf(it)) }).containsOnly(OTHER_TOKEN)
    }

    @Test
    fun `묶음 신청에서 남이 잡은 정류장만 R0016이고 앞뒤의 빈 정류장은 성공한다`() {
        val first = env.stop()
        val held = env.stop().also { env.book(UUID.randomUUID(), it) }
        val last = env.stop()

        val items = env.apply(UUID.randomUUID(), first, held, last).items

        assertThat(items.map { it.stopId }).containsExactly(first.id, held.id, last.id)
        items[0].assertBooked()
        items[1].assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        items[2].assertBooked()
    }

    @Test
    @Timeout(60)
    fun `두 회원이 서로 다른 순서의 정류장 묶음을 동시에 신청해도 교착 없이 끝나고 정류장마다 한 명만 잡는다`() {
        repeat(5) {
            val stops = List(6) { env.stop() }

            val responses = race(
                listOf(
                    { reserveAll(UUID.randomUUID(), stops) },
                    { reserveAll(UUID.randomUUID(), stops.reversed()) },
                ),
            ).map { it.getOrThrow() }

            assertThat(responses.map { it.results.size }).containsExactly(6, 6)
            assertThat(responses.flatMap { it.results }.mapNotNull { it.errorCode }).hasSize(6).containsOnly(
                ReservationResult.STOP_ALREADY_HELD.code,
            )
            assertThat(stops.map { activeOn(it).size }).containsOnly(1)
        }
    }

    private companion object {

        const val OTHER_TOKEN = "other-token"
    }
}
