package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.security.LoginSite
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse

/** JSON만 받는 API에 multipart 본문을 보내면 서버 오류가 아니라 415인지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("multipart 요청 거절")
class MultipartRequestSpecTest {

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    @Test
    fun `boundary가 없는 multipart로 로그인하면 415다`() = assertUnsupported("multipart/form-data")

    @Test
    fun `boundary가 있는 multipart로 로그인해도 415다`() = assertUnsupported("multipart/form-data; boundary=$BOUNDARY")

    private fun assertUnsupported(contentType: String) {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/auth/login"))
            .header("Content-Type", contentType)
            .POST(BodyPublishers.ofString(BODY))
        siteHeader(LoginSite.USER).forEach { (name, value) -> request.header(name, value) }

        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(415)
        assertThat(jsonMapper.readTree(response.body()).path("code").asString()).isEqualTo("00282")
    }

    private companion object {

        const val BOUNDARY = "spec-boundary"

        const val BODY =
            "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"loginId\"\r\n\r\nnobody\r\n--$BOUNDARY--\r\n"
    }
}
