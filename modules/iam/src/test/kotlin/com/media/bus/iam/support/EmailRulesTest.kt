package com.media.bus.iam.support

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

@DisplayName("이메일 정리와 고르기 규칙")
class EmailRulesTest {

    private fun pick(email: String, vararg candidates: String): String? = pickByEmail(candidates.toList(), email) { it }

    @Test
    fun `앞뒤 공백을 빼고 소문자로 바꾼다`() {
        assertThat(normalizeEmail("  User@Example.TEST ")).isEqualTo("user@example.test")
    }

    @Test
    fun `서버의 언어 설정이 달라도 같은 값이 나온다`() {
        val before = Locale.getDefault()

        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            assertThat(normalizeEmail("INFO@EXAMPLE.TEST")).isEqualTo("info@example.test")
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `후보가 하나면 대소문자가 달라도 고른다`() {
        assertThat(pick("USER@example.test", "User@example.test")).isEqualTo("User@example.test")
    }

    @Test
    fun `후보가 여럿이면 공백을 뺀 입력과 글자가 같은 것을 고른다`() {
        assertThat(pick(" User@example.test ", "user@example.test", "User@example.test")).isEqualTo("User@example.test")
    }

    @Test
    fun `후보가 여럿인데 글자가 같은 것이 없으면 고르지 않는다`() {
        assertThat(pick("USER@example.test", "user@example.test", "User@example.test")).isNull()
    }

    @Test
    fun `후보가 없으면 고르지 않는다`() {
        assertThat(pick("user@example.test")).isNull()
    }
}
