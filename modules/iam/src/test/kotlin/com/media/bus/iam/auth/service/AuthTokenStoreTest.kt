package com.media.bus.iam.auth.service

import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.*

@DisplayName("메일 토큰 저장소")
class AuthTokenStoreTest {

    private val valueOps = mockk<ValueOperations<String, String>>()
    private val redisTemplate = mockk<StringRedisTemplate> { every { opsForValue() } returns valueOps }
    private val store = AuthTokenStore(redisTemplate)

    private val memberId = UUID.randomUUID()
    private val ticket = PasswordResetTicket(memberId, UUID.randomUUID())
    private val ticketValue = "$memberId:${ticket.passwordRevision}"

    @Test
    fun `이메일 인증 토큰은 회원 ID를 24시간 담고 확인과 동시에 지운다`() {
        every { valueOps.set(any(), any(), any<Duration>()) } just Runs
        every { valueOps.getAndDelete("email-verify:token") } returns memberId.toString()
        every { valueOps.getAndDelete("email-verify:none") } returns null

        store.issueEmailToken(memberId)

        verify(exactly = 1) { valueOps.set(match { it.startsWith("email-verify:") }, memberId.toString(), Duration.ofHours(24)) }
        assertThat(store.takeEmailToken("token")).isEqualTo(memberId)
        assertThat(store.takeEmailToken("none")).isNull()
    }

    @Test
    fun `재설정 토큰은 회원 ID와 비밀번호 버전을 1시간 담는다`() {
        every { valueOps.set(any(), any(), any<Duration>()) } just Runs

        store.issueResetToken(ticket)

        verify(exactly = 1) { valueOps.set(match { it.startsWith("password-reset:") }, ticketValue, Duration.ofHours(1)) }
    }

    @Test
    fun `재설정 토큰은 조회할 때는 남기고 꺼낼 때만 지운다`() {
        every { valueOps.get("password-reset:token") } returns ticketValue
        every { valueOps.getAndDelete("password-reset:token") } returns ticketValue

        assertThat(store.findResetTicket("token")).isEqualTo(ticket)
        verify(exactly = 0) { valueOps.getAndDelete(any()) }

        assertThat(store.takeResetTicket("token")).isEqualTo(ticket)
        verify(exactly = 1) { valueOps.getAndDelete("password-reset:token") }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "not-a-uuid",
            "00000000-0000-0000-0000-000000000001",
            "00000000-0000-0000-0000-000000000001:",
            "00000000-0000-0000-0000-000000000001:not-a-uuid",
            "00000000-0000-0000-0000-000000000001:00000000-0000-0000-0000-000000000002:extra",
        ],
    )
    fun `읽을 수 없는 재설정 토큰 값은 없는 토큰으로 본다`(value: String) {
        every { valueOps.get("password-reset:token") } returns value
        every { valueOps.getAndDelete("password-reset:token") } returns value

        assertThat(store.findResetTicket("token")).isNull()
        assertThat(store.takeResetTicket("token")).isNull()
    }
}
