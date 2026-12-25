package com.media.bus.app

import com.media.bus.app.adapter.IamContractAdminAdapter
import com.media.bus.app.adapter.IamContractPricingAdminAdapter
import com.media.bus.app.adapter.IamExistingSaleAdminAdapter
import com.media.bus.app.adapter.IamPartnerBookingAdapter
import com.media.bus.app.adapter.IamRegionLookupAdapter
import com.media.bus.app.adapter.IamReservationAdminAdapter
import com.media.bus.app.adapter.IamStopAdminAdapter
import com.media.bus.app.adapter.IamStopGradeAdminAdapter
import com.media.bus.app.adapter.ReservationMemberLookupAdapter
import com.media.bus.app.adapter.ReservationStopLookupAdapter
import com.media.bus.app.security.ApiPathPolicy
import com.media.bus.app.security.SessionAuthenticationFilter
import com.media.bus.app.web.logIn
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.port.ContractAdminPort
import com.media.bus.iam.port.ContractPricingAdminPort
import com.media.bus.iam.port.ExistingSaleAdminPort
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.port.ReservationAdminPort
import com.media.bus.iam.port.ReservationPartnerPort
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.reservation.contract.port.MemberLookupPort
import com.media.bus.reservation.reservation.port.StopLookupPort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.security.web.SecurityFilterChain
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 앱 전체 컨텍스트 기동과 공개 표면 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "management.server.port=0",
        "server.address=127.0.0.1",
        "spring.datasource.url=jdbc:h2:mem:bus-context-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.liquibase.enabled=false",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "management.health.redis.enabled=false",
        "reservation.hold.expiry-enabled=false",
        "cookie.secure=false",
        "app.session.in-memory=true",
        "cors.allowed-origin=http://localhost:3000",
        "cors.admin-allowed-origin=http://admin.localhost:3001",
        "seoul.api.key=dummy",
        "app.security.expose-api-docs=false",
    ],
)
@DisplayName("앱 전체 컨텍스트")
class BusApplicationContextTest {

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var handlerMapping: RequestMappingHandlerMapping

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Value("\${local.server.port}")
    private var publicPort: Int = 0

    @Value("\${local.management.port}")
    private var managementPort: Int = 0

    private val http = HttpClient.newHttpClient()

    private fun get(
        port: Int,
        path: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET()
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `공개 포트 보안 체인은 하나이고 인증 필터가 들어 있다`() {
        val chains = context.getBeansOfType(SecurityFilterChain::class.java).values

        assertThat(chains).hasSize(1)
        assertThat(chains.single().filters).anyMatch { it is SessionAuthenticationFilter }
    }

    @Test
    fun `포트마다 app 어댑터가 정확히 하나 연결된다`() {
        assertThat(context.getBean(StopLookupPort::class.java)).isInstanceOf(ReservationStopLookupAdapter::class.java)
        assertThat(context.getBean(MemberLookupPort::class.java)).isInstanceOf(ReservationMemberLookupAdapter::class.java)
        assertThat(context.getBean(StopAdminPort::class.java)).isInstanceOf(IamStopAdminAdapter::class.java)
        assertThat(context.getBean(StopGradeAdminPort::class.java)).isInstanceOf(IamStopGradeAdminAdapter::class.java)
        assertThat(context.getBean(RegionLookupPort::class.java)).isInstanceOf(IamRegionLookupAdapter::class.java)
        assertThat(context.getBean(ContractAdminPort::class.java)).isInstanceOf(IamContractAdminAdapter::class.java)
        assertThat(context.getBean(ContractPricingAdminPort::class.java)).isInstanceOf(IamContractPricingAdminAdapter::class.java)
        assertThat(context.getBean(ReservationAdminPort::class.java)).isInstanceOf(IamReservationAdminAdapter::class.java)
        assertThat(context.getBean(ExistingSaleAdminPort::class.java)).isInstanceOf(IamExistingSaleAdminAdapter::class.java)
        assertThat(context.getBean(ReservationPartnerPort::class.java)).isInstanceOf(IamPartnerBookingAdapter::class.java)
    }

    @Test
    fun `실제 핸들러 매핑은 모두 라우트 허용 목록 안에 있고 internal 경로가 없다`() {
        val paths = handlerMapping.handlerMethods.keys.flatMap { it.patternValues }
        val outside = paths.filterNot { it == "/error" || ApiPathPolicy.isRoutable(it, exposeApiDocs = false) }

        assertThat(paths).isNotEmpty
        assertThat(paths).noneMatch { it.startsWith("/api/v1/internal") }
        assertThat(outside).isEmpty()
    }

    @Test
    fun `Actuator 는 관리 포트에서만 열리고 공개 포트에서는 404 다`() {
        assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200)
        assertThat(get(publicPort, "/actuator/health").statusCode()).isEqualTo(404)
        assertThat(get(publicPort, "/error").statusCode()).isEqualTo(404)
        assertThat(get(publicPort, "/api/v1/internal/stop").statusCode()).isEqualTo(404)
    }

    @Test
    fun `로그인하지 않은 보호 API 는 401, 로그인했어도 없는 경로는 500 이 아니라 404 다`() {
        assertThat(get(publicPort, "/api/v1/member/me", siteHeader(LoginSite.USER)).statusCode()).isEqualTo(401)

        val principal = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
        val response = get(publicPort, "/api/v1/stop/no-such-path", sessionRepository.logIn(principal))

        assertThat(response.statusCode()).isEqualTo(404)
        assertThat(response.body()).contains("\"code\":\"00280\"")
    }
}
