package com.media.bus.content.storage

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** 이미지 업로드 URL의 만료 보정과 서명 헤더 */
@DisplayName("이미지 업로드 URL 만료 보정과 서명 헤더")
class ContentStorageExpirySpecTest {

    private val properties = ContentStorageProperties(
        endpoint = "http://127.0.0.1:9",
        region = "us-east-1",
        bucket = "test-images",
        accessKey = "test-access-key",
        secretKey = "test-secret-key",
        publicBaseUrl = "https://img.example.test",
        pathStyle = true,
        allowDefaultCredentials = false,
    )

    @Test
    fun `이미지 업로드 URL에는 If-None-Match를 넣지 않는다`() {
        val upload = contentStorage(properties).presignUpload("portfolio/a.webp", "image/webp", 1234)

        assertThat(query(upload.url).getValue("X-Amz-SignedHeaders").split(';'))
            .contains("content-length", "content-type", "host")
            .doesNotContain("if-none-match")
        assertThat(upload.headers).isEqualTo(mapOf("Content-Type" to "image/webp"))
    }

    @Test
    fun `업로드 URL 만료가 1초 미만이면 1초로 서명한다`() {
        listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(-1), Duration.ofMillis(500)).forEach { configured ->
            assertExpires(configured, 1)
        }
    }

    @Test
    fun `업로드 URL 만료가 7일을 넘으면 7일로 서명한다`() {
        listOf(Duration.ofDays(7).plusSeconds(1), Duration.ofDays(30)).forEach { configured ->
            assertExpires(configured, 604_800)
        }
    }

    @Test
    fun `업로드 URL 만료가 1초에서 7일 사이면 설정값 그대로 서명한다`() {
        listOf(Duration.ofSeconds(1), Duration.ofMinutes(10), Duration.ofDays(7)).forEach { configured ->
            assertExpires(configured, configured.toSeconds())
        }
    }

    /** 서명한 유효 시간과 응답의 만료 시각이 모두 기대한 초와 같은지 본다 */
    private fun assertExpires(configured: Duration, expectedSeconds: Long) {
        val upload = contentStorage(properties.copy(uploadExpiry = configured)).presignUpload("portfolio/a.webp", "image/webp", 1234)
        val query = query(upload.url)
        val signedAt = LocalDateTime.parse(query.getValue("X-Amz-Date"), SIGNED_AT_FORMAT).toInstant(ZoneOffset.UTC)
        val expiresAt: Instant = upload.expiresAt.toInstant().truncatedTo(ChronoUnit.SECONDS)

        assertThat(query.getValue("X-Amz-Expires")).`as`(configured.toString()).isEqualTo(expectedSeconds.toString())
        assertThat(expiresAt).`as`(configured.toString()).isEqualTo(signedAt.plusSeconds(expectedSeconds))
    }

    private fun query(url: String): Map<String, String> = URI.create(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    private companion object {

        val SIGNED_AT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    }
}
