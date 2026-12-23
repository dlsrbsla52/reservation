package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingForm
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.WRONG_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.partnerMe
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.layout.PatternLayout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Op
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.URLEncoder
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** 로그 수준을 DEBUG로 켠 채 요청을 보내 파트너의 요청 내용과 계정의 개인정보가 로그에 남지 않는지 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 로그의 개인정보")
class PartnerLogPrivacySpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `파트너 API에 보낸 검색어와 신청 내용과 담당자는 로그와 감사 로그에 남지 않는다`() {
        api.prepareBookingTables()
        val partner = api.readyPartner()
        val stop = api.inTransaction { saveStops(StopSpec("로그정류장${UUID.randomUUID()}")) }.single()
        val keyword = "검색어${UUID.randomUUID()}"
        val advertiser = "광고주${UUID.randomUUID()}"
        val memo = "메모${UUID.randomUUID()}"
        val contactName = "담당자${UUID.randomUUID()}"
        val contactPhone = "010-%04d-%04d".format(Random.nextInt(10_000), Random.nextInt(10_000))
        val contactEmail = "log-${UUID.randomUUID().toString().take(8)}@example.com"
        val form = BookingForm(3, advertiser, contactName, contactPhone, contactEmail, memo)
        val encodedKeyword = URLEncoder.encode(keyword, Charsets.UTF_8)
        lateinit var created: HttpResponse<String>
        lateinit var me: HttpResponse<String>

        val logs = logsOf {
            api.send("GET", "/partner/stops?keyword=$encodedKeyword", partner.headers)
            api.send("POST", "/partner/bookings", partner.headers, """{"stopIds":"x"${form.fields()}}""")
            api.requestBookings(partner.headers, listOf(stop.pk), koreaToday().plusDays(30), form = form.copy(contactEmail = "x$contactEmail@"))
            created = api.requestBookings(partner.headers, listOf(stop.pk), koreaToday().plusDays(30), form = form)
            api.myBookings(partner.headers)
            api.bookingDetail(partner.headers, api.data(created).path("results").path(0).uuid("bookingId"))
            me = api.partnerMe(partner.headers)
        }

        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stop.pk to BOOKED_OK)
        api.assertSuccess(me)
        assertThat(me.body()).contains(contactName, contactPhone, contactEmail)
        val values = arrayOf(keyword, encodedKeyword, advertiser, memo, contactName, contactPhone, contactEmail)
        assertThat(logs).contains("/api/v1/partner/stops?keyword=***", "/api/v1/partner/bookings")
        assertThat(logs).doesNotContain(*values)
        assertThat(
            api.auditRows {
                Op.TRUE
            }.flatMap { listOfNotNull(it.detail, it.targetId) },
        ).allSatisfy { assertThat(it).doesNotContain(*values) }
    }

    @Test
    fun `계정을 만들고 다시 발급하고 로그인하는 동안 비밀번호와 이메일과 전화번호는 로그에 남지 않는다`() {
        val admin = api.admin()
        val agencyId = api.saveAgency()
        val loginId = api.newLoginId()
        val email = api.emailOf(loginId)

        val logs = logsOf {
            api.assertRejected(createAccount(agencyId, admin.headers, api.accountBody("a", email = email)), 400, "00260")
            val created = createAccount(agencyId, admin.headers, api.accountBody(loginId))
            api.assertSuccess(created)
            api.assertRejected(createAccount(agencyId, admin.headers, api.accountBody(loginId)), 409, "00250")
            api.assertSuccess(api.send("GET", api.accountsPath(agencyId), admin.headers))
            api.assertRejected(api.requestLogIn(loginId, WRONG_PASSWORD), 401, "00221")

            val account = "${api.accountsPath(agencyId)}/${api.data(created).path("memberId").asString()}"
            api.assertSuccess(api.send("POST", "$account/temporary-password", admin.headers, """{"password":"$TEMPORARY_PASSWORD"}"""))
            api.assertSuccess(api.requestLogIn(loginId, TEMPORARY_PASSWORD))
        }

        assertThat(logs).contains("-> 400", "-> 409", "/temporary-password")
        assertThat(logs).doesNotContain(email, PHONE_NUMBER, PASSWORD, TEMPORARY_PASSWORD, WRONG_PASSWORD, CHANGED_PASSWORD)
    }

    private fun createAccount(
        agencyId: UUID,
        headers: Map<String, String>,
        body: String,
    ) = api.send("POST", api.accountsPath(agencyId), headers, body)

    /** 블록을 실행하는 동안 앱이 남긴 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다 */
    private fun logsOf(block: () -> Unit): String {
        val lines = ConcurrentLinkedQueue<String>()
        val drained = CountDownLatch(1)
        val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
        val appender = object : AbstractAppender("파트너로그검증", null, layout, false, emptyArray()) {
            override fun append(event: LogEvent) {
                if (event.message.formattedMessage == DRAIN_MARKER) drained.countDown()
                else lines += layout.toSerializable(event)
            }
        }
        val context = LogManager.getContext(false) as LoggerContext
        appender.start()
        context.configuration.rootLogger.addAppender(appender, null, null)
        Configurator.setLevel(APP_LOGGER, Level.DEBUG)

        try {
            block()
            LogManager.getLogger(APP_LOGGER).info(DRAIN_MARKER)
            assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            context.configuration.removeLogger(APP_LOGGER)
            context.configuration.rootLogger.removeAppender(appender.name)
            context.updateLoggers()
            appender.stop()
        }

        return lines.joinToString("")
    }

    private companion object {

        const val APP_LOGGER = "com.media.bus"
        const val DRAIN_MARKER = "파트너 로그 수집 끝"
    }
}
