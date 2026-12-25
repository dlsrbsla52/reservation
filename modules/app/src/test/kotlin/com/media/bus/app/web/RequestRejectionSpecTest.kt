package com.media.bus.app.web

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublisher
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.util.*

/** 컨트롤러에 닿기 전에 거절한 요청도 브라우저가 읽을 수 있는 표준 오류로 응답하는지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("요청 거절 응답")
class RequestRejectionSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    @ParameterizedTest
    @ValueSource(strings = [USER_ORIGIN, ADMIN_ORIGIN])
    fun `길이를 밝힌 1MB 초과 JSON은 413이고 허용 origin 헤더가 붙는다`(origin: String) {
        val response = send("POST", LOGIN_PATH, BodyPublishers.ofString(TOO_LARGE_JSON), siteHeader(LoginSite.USER) + originHeader(origin))

        assertTooLarge(response)
        assertAllowedOrigin(response, origin)
    }

    @Test
    fun `관리자 경로에 관리자 origin으로 1MB 초과 JSON을 보내면 413이고 관리자 origin 헤더가 붙는다`() {
        val response = sendTooLargeToAdmin(ADMIN_ORIGIN)

        assertTooLarge(response)
        assertAllowedOrigin(response, ADMIN_ORIGIN)
    }

    @Test
    fun `관리자 경로에 일반 origin으로 1MB 초과 JSON을 보내면 403이고 허용 헤더가 없다`() {
        assertOriginRejected(sendTooLargeToAdmin(USER_ORIGIN))
    }

    @Test
    fun `정상 크기 요청은 성공과 400과 401 모두 허용 origin 헤더가 한 번만 나온다`() {
        val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
        val site = siteHeader(LoginSite.USER)
        val origin = originHeader(USER_ORIGIN)

        val success = send("GET", "/api/v1/auth/sessions", BodyPublishers.noBody(), sessionRepository.logIn(member) + origin)
        val badRequest = send("POST", LOGIN_PATH, BodyPublishers.ofString("{"), site + origin)
        val unauthorized = send("GET", "/api/v1/auth/sessions", BodyPublishers.noBody(), site + origin)

        assertThat(listOf(success, badRequest, unauthorized).map { it.statusCode() }).containsExactly(200, 400, 401)
        listOf(success, badRequest, unauthorized).forEach { assertAllowedOrigin(it, USER_ORIGIN) }
    }

    @ParameterizedTest
    @CsvSource(
        "$LOGIN_PATH, $UNKNOWN_ORIGIN",
        "$ADMIN_PATH, $UNKNOWN_ORIGIN",
        "$ADMIN_PATH, $USER_ORIGIN",
    )
    fun `허용하지 않은 origin의 정상 크기 요청은 403이고 허용 헤더가 없다`(path: String, origin: String) {
        val site = if (path == ADMIN_PATH) LoginSite.ADMIN else LoginSite.USER

        assertOriginRejected(send("POST", path, BodyPublishers.ofString("{}"), siteHeader(site) + originHeader(origin)))
    }

    @ParameterizedTest
    @CsvSource("$LOGIN_PATH, $USER_ORIGIN", "$ADMIN_PATH, $ADMIN_ORIGIN")
    fun `preflight는 200과 허용 메서드를 준다`(path: String, origin: String) {
        val response = preflight(path, origin)

        assertThat(response.statusCode()).isEqualTo(200)
        assertAllowedOrigin(response, origin)
        assertThat(response.headers().allValues("Access-Control-Allow-Methods").flatMap { it.split(",") }.map { it.trim() })
            .containsExactlyInAnyOrder("GET", "POST", "PUT", "DELETE", "OPTIONS")
    }

    @ParameterizedTest
    @CsvSource("$LOGIN_PATH, $UNKNOWN_ORIGIN", "$ADMIN_PATH, $USER_ORIGIN")
    fun `허용하지 않은 origin의 preflight는 403이고 허용 헤더가 없다`(path: String, origin: String) {
        assertOriginRejected(preflight(path, origin))
    }

    @ParameterizedTest
    @ValueSource(strings = [LOGIN_PATH, "/api/v1/content/inquiry", "/api/v1/content/notice"])
    fun `로그인 없이 나눠 보낸 1MB 초과 form PUT은 500이 아니라 413이다`(path: String) {
        val form = "name=${"a".repeat(ONE_MB)}"

        assertTooLarge(send("PUT", path, chunked(form), siteHeader(LoginSite.USER), "application/x-www-form-urlencoded"))
    }

    @Test
    fun `로그인 없이 나눠 보낸 1MB 초과 JSON은 413이다`() {
        assertTooLarge(send("POST", LOGIN_PATH, chunked(TOO_LARGE_JSON), siteHeader(LoginSite.USER)))
    }

    private fun sendTooLargeToAdmin(origin: String): HttpResponse<String> =
        send("POST", ADMIN_PATH, BodyPublishers.ofString(TOO_LARGE_JSON), siteHeader(LoginSite.ADMIN) + originHeader(origin))

    private fun preflight(path: String, origin: String): HttpResponse<String> = send(
        "OPTIONS",
        path,
        BodyPublishers.noBody(),
        originHeader(origin) + mapOf("Access-Control-Request-Method" to "POST", "Access-Control-Request-Headers" to "x-site"),
    )

    private fun assertTooLarge(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(413)
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/json")
        val error = jsonMapper.readTree(response.body())
        assertThat(error.path("code").asString()).isEqualTo("00283")
        assertThat(error.path("status").asInt()).isEqualTo(413)
        assertThat(error.path("message").asString()).isNotBlank()
    }

    private fun assertAllowedOrigin(response: HttpResponse<String>, origin: String) {
        assertThat(response.headers().allValues(ALLOW_ORIGIN)).containsExactly(origin)
        assertThat(response.headers().allValues(ALLOW_CREDENTIALS)).containsExactly("true")
    }

    private fun assertOriginRejected(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(403)
        assertThat(response.headers().allValues(ALLOW_ORIGIN)).isEmpty()
        assertThat(response.headers().allValues(ALLOW_CREDENTIALS)).isEmpty()
    }

    private fun originHeader(origin: String): Map<String, String> = mapOf("Origin" to origin)

    /** 길이를 모르는 본문으로 만들어 `Transfer-Encoding: chunked`로 보내게 한다 */
    private fun chunked(body: String): BodyPublisher = BodyPublishers.ofInputStream { body.byteInputStream() }

    private fun send(
        method: String,
        path: String,
        body: BodyPublisher,
        headers: Map<String, String>,
        contentType: String = "application/json",
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", contentType)
            .method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {

        const val ONE_MB = 1024 * 1024
        const val LOGIN_PATH = "/api/v1/auth/login"
        const val ADMIN_PATH = "/api/v1/admin/members"
        const val USER_ORIGIN = "http://localhost:3000"
        const val ADMIN_ORIGIN = "http://admin.localhost:3001"
        const val UNKNOWN_ORIGIN = "http://unknown.localhost:3999"
        const val ALLOW_ORIGIN = "Access-Control-Allow-Origin"
        const val ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials"

        val TOO_LARGE_JSON = """{"loginId":"${"a".repeat(ONE_MB)}","password":"x"}"""
    }
}
