package com.media.bus.lint.ktlint

import com.pinterest.ktlint.test.KtLintAssertThat.Companion.assertThatRule
import org.junit.jupiter.api.Test

class TestQualityRulesTest {

    private val relaxedRule = assertThatRule { NoRelaxedMockRule() }
    private val assertionRule = assertThatRule { TestHasAssertionRule() }

    @Test
    fun `relaxed 목은 위반이다`() {
        relaxedRule("val m = mockk<Foo>(relaxed = true)\n").hasLintViolationWithoutAutoCorrect(1, 20, NoRelaxedMockRule.MESSAGE)
    }

    @Test
    fun `relaxUnitFun 목과 엄격한 목은 통과한다`() {
        relaxedRule("val a = mockk<Foo>(relaxUnitFun = true)\nval b = mockk<Foo>()\n").hasNoLintViolations()
    }

    @Test
    fun `검증이 없는 테스트는 위반이다`() {
        assertionRule("class T {\n    @Test\n    fun `검증 없음`() {\n        service.run()\n    }\n}\n")
            .hasLintViolationWithoutAutoCorrect(3, 9, TestHasAssertionRule.MESSAGE)
    }

    @Test
    fun `assert나 verify가 있으면 통과한다`() {
        val code = "class T {\n    @Test\n    fun `결과 검증`() {\n        assertThat(service.run()).isEqualTo(1)\n    }\n\n" +
            "    @Test\n    fun `협력 검증`() {\n        service.run()\n        verify { repo.save(any()) }\n    }\n}\n"
        assertionRule(code).hasNoLintViolations()
    }

    @Test
    fun `같은 파일의 검증 도우미를 부르면 통과한다`() {
        val code = "class T {\n    @Test\n    fun `도우미로 검증`() {\n        check(1)\n    }\n\n" +
            "    private fun check(v: Int) {\n        compare(v)\n    }\n\n" +
            "    private fun compare(v: Int) {\n        assertThat(v).isEqualTo(1)\n    }\n}\n"
        assertionRule(code).hasNoLintViolations()
    }
}
