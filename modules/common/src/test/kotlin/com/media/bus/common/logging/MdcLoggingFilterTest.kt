package com.media.bus.common.logging

import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.MDC
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import java.util.concurrent.atomic.AtomicReference

@DisplayName("MdcLoggingFilter")
class MdcLoggingFilterTest {

    private val filterChain = mockk<FilterChain>(relaxUnitFun = true)
    private val filter = MdcLoggingFilter()

    @BeforeEach
    fun setUp() {
        SecurityContextHolder.clearContext()
        MDC.clear()
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        MDC.clear()
    }

    // ── X-Request-ID 처리 ─────────────────────────────────────────────────────

    @Nested
    @DisplayName("X-Request-ID 처리")
    inner class RequestIdTest {

        @Test
        fun `X-Request-ID 헤더가 있으면 MDC에 해당 값을 주입한다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "my-predefined-request-id")
            val captured = captureFromMdc("requestId")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).isEqualTo("my-predefined-request-id")
        }

        @Test
        fun `X-Request-ID 헤더가 없으면 UUID를 생성하여 MDC에 주입한다`() {
            val captured = captureFromMdc("requestId")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(captured.get())
                .isNotNull()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        }

        @ParameterizedTest
        @ValueSource(strings = ["a b", "id\nERROR 위조한 줄", "한글", "x;y"])
        fun `형식이 다른 X-Request-ID 헤더는 버리고 UUID를 생성한다`(value: String) {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", value)
            val captured = captureFromMdc("requestId")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        }

        @Test
        fun `65자 이상인 X-Request-ID 헤더는 버리고 UUID를 생성한다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "a".repeat(65))
            val captured = captureFromMdc("requestId")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).hasSize(36)
        }

        @Test
        fun `공백 X-Request-ID 헤더는 무시하고 UUID를 생성한다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "   ")
            val captured = captureFromMdc("requestId")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(captured.get())
                .isNotBlank()
                .doesNotContainOnlyWhitespaces()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        }

        @Test
        fun `응답 헤더 X-Request-ID에 requestId를 반환한다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "trace-001")
            val response = MockHttpServletResponse()

            filter.doFilter(request, response, filterChain)

            assertThat(response.getHeader("X-Request-ID")).isEqualTo("trace-001")
        }

        @Test
        fun `헤더 없을 때 응답 X-Request-ID는 자동 생성된 UUID다`() {
            val response = MockHttpServletResponse()

            filter.doFilter(MockHttpServletRequest(), response, filterChain)

            assertThat(response.getHeader("X-Request-ID"))
                .isNotNull()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        }

        @Test
        fun `요청과 응답의 X-Request-ID가 동일한 값이다`() {
            val request = MockHttpServletRequest()
            val response = MockHttpServletResponse()
            val capturedMdc = captureFromMdc("requestId")

            filter.doFilter(request, response, filterChain)

            assertThat(response.getHeader("X-Request-ID")).isEqualTo(capturedMdc.get())
        }
    }

    // ── memberId 처리 ───────────────────────────────────────────────────────────

    @Nested
    @DisplayName("memberId 처리")
    inner class MemberIdTest {

        @Test
        fun `클라이언트가 보낸 X-User-Id 헤더는 MDC에 넣지 않는다(위조 방지)`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-User-Id", "forged-user")
            val captured = captureFromMdc("memberId")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            // 회원 ID는 인증 필터가 토큰을 검증한 뒤에만 넣는다
            assertThat(captured.get()).isNull()
        }

        @Test
        fun `anonymousUser일 때 memberId를 MDC에 주입하지 않는다`() {
            val anonymousAuth = UsernamePasswordAuthenticationToken(
                "anonymousUser",
                null,
                listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")),
            )
            SecurityContextHolder.getContext().authentication = anonymousAuth
            val captured = captureFromMdc("memberId")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).isNull()
        }

        @Test
        fun `SecurityContext가 비어있으면 memberId를 MDC에 주입하지 않는다`() {
            val captured = captureFromMdc("memberId")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).isNull()
        }

        @Test
        fun `인증 객체가 있어도 isAuthenticated()가 false면 주입하지 않는다`() {
            val unauthenticated = UsernamePasswordAuthenticationToken.unauthenticated("some-user", null)
            SecurityContextHolder.getContext().authentication = unauthenticated
            val captured = captureFromMdc("memberId")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(captured.get()).isNull()
        }
    }

    // ── MDC 생명주기 ──────────────────────────────────────────────────────────

    @Nested
    @DisplayName("MDC 생명주기")
    inner class MdcLifecycleTest {

        @Test
        fun `체인 안에서 인증 필터가 넣은 memberId는 요청이 끝나면 이 필터가 지운다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "trace-001")
            val capturedRequestId = AtomicReference<String>()
            every { filterChain.doFilter(any(), any()) } answers {
                capturedRequestId.set(MDC.get("requestId"))
                // 인증 필터 역할: 검증된 회원 ID를 넣기만 한다
                MDC.put(MdcLoggingFilter.MDC_MEMBER_ID, "verified-member")
            }

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(capturedRequestId.get()).isEqualTo("trace-001")
            assertThat(MDC.get("memberId")).isNull()
        }

        @Test
        fun `요청 완료 후 requestId가 MDC에서 제거된다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "trace-001")

            filter.doFilter(request, MockHttpServletResponse(), filterChain)

            assertThat(MDC.get("requestId")).isNull()
        }

        @Test
        fun `요청 완료 후 memberId가 MDC에서 제거된다`() {
            authenticateAs("user-abc")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(MDC.get("memberId")).isNull()
        }

        @Test
        fun `필터 체인에서 ServletException이 발생해도 MDC가 정리된다`() {
            val request = MockHttpServletRequest()
            request.addHeader("X-Request-ID", "error-request")
            authenticateAs("user-xyz")
            every { filterChain.doFilter(any(), any()) } throws ServletException("downstream error")

            assertThatThrownBy { filter.doFilter(request, MockHttpServletResponse(), filterChain) }
                .isInstanceOf(ServletException::class.java)
                .hasMessage("downstream error")

            assertThat(MDC.get("requestId")).isNull()
            assertThat(MDC.get("memberId")).isNull()
        }

        @Test
        fun `필터 체인에서 RuntimeException이 발생해도 MDC가 정리된다`() {
            authenticateAs("user-xyz")
            every { filterChain.doFilter(any(), any()) } throws RuntimeException("unexpected")

            assertThatThrownBy { filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain) }
                .isInstanceOf(RuntimeException::class.java)

            assertThat(MDC.get("requestId")).isNull()
            assertThat(MDC.get("memberId")).isNull()
        }

        @Test
        fun `연속 요청 간 MDC 값이 격리된다 — 이전 요청의 requestId가 남지 않는다`() {
            val firstCapture = AtomicReference<String>()
            every { filterChain.doFilter(any(), any()) } answers { firstCapture.set(MDC.get("requestId")) }
            val firstRequest = MockHttpServletRequest()
            firstRequest.addHeader("X-Request-ID", "req-1")
            filter.doFilter(firstRequest, MockHttpServletResponse(), filterChain)

            val secondCapture = AtomicReference<String>()
            every { filterChain.doFilter(any(), any()) } answers { secondCapture.set(MDC.get("requestId")) }
            val secondRequest = MockHttpServletRequest()
            secondRequest.addHeader("X-Request-ID", "req-2")
            filter.doFilter(secondRequest, MockHttpServletResponse(), filterChain)

            assertThat(firstCapture.get()).isEqualTo("req-1")
            assertThat(secondCapture.get()).isEqualTo("req-2")
        }

        @Test
        fun `필터가 관리하지 않는 외부 MDC 필드는 제거하지 않는다`() {
            MDC.put("externalKey", "external-value")

            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse(), filterChain)

            assertThat(MDC.get("externalKey")).isEqualTo("external-value")
        }
    }

    // ── 헬퍼 ──────────────────────────────────────────────────────────────────

    /** filterChain.doFilter() 실행 시점의 MDC 값을 캡처하는 AtomicReference를 반환한다. */
    private fun captureFromMdc(key: String): AtomicReference<String?> {
        val ref = AtomicReference<String?>()
        every { filterChain.doFilter(any(), any()) } answers { ref.set(MDC.get(key)) }

        return ref
    }

    private fun authenticateAs(username: String) {
        val auth = UsernamePasswordAuthenticationToken(
            username,
            null,
            listOf(SimpleGrantedAuthority("ROLE_USER")),
        )
        SecurityContextHolder.getContext().authentication = auth
    }
}
