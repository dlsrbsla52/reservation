package com.media.bus.lint.ktlint

import com.pinterest.ktlint.test.KtLintAssertThat.Companion.assertThatRule
import com.pinterest.ktlint.test.LintViolation
import org.junit.jupiter.api.Test

class BlankLineRulesTest {

    private val returnRule = assertThatRule { BlankLineBeforeReturnRule() }
    private val controlRule = assertThatRule { BlankLineAroundControlBlockRule() }
    private val classBodyRule = assertThatRule { ClassBodyFirstBlankLineRule() }

    @Test
    fun `return 앞에 빈 줄이 없으면 넣는다`() {
        returnRule("fun a(): Int {\n    val x = 1\n    return x\n}\n")
            .hasLintViolation(3, 5, BlankLineBeforeReturnRule.MESSAGE)
            .isFormattedAs("fun a(): Int {\n    val x = 1\n\n    return x\n}\n")
    }

    @Test
    fun `return에 붙은 주석 위에 빈 줄을 넣는다`() {
        returnRule("fun a(): Int {\n    val x = 1\n    // 결과\n    return x\n}\n")
            .hasLintViolation(4, 5, BlankLineBeforeReturnRule.MESSAGE)
            .isFormattedAs("fun a(): Int {\n    val x = 1\n\n    // 결과\n    return x\n}\n")
    }

    @Test
    fun `블록의 첫 문장이거나 식 안에 든 return은 보지 않는다`() {
        val code = "fun a(x: Int?): Int {\n    return 1\n}\n\n" +
            "fun b(x: Int?): Int {\n    val y = x ?: return 0\n    if (y > 1) return 1\n\n    return y\n}\n\n" +
            "fun c(x: List<Int>) = x.map {\n    return@map it\n}\n"
        returnRule(code).hasNoLintViolations()
    }

    @Test
    fun `제어문 블록 앞뒤에 빈 줄이 없으면 넣는다`() {
        val code = "fun a(x: Int) {\n    val y = x\n    if (y > 1) {\n        run()\n    }\n    done()\n}\n"
        controlRule(code)
            .hasLintViolations(
                LintViolation(3, 5, BlankLineAroundControlBlockRule.MESSAGE),
                LintViolation(6, 5, BlankLineAroundControlBlockRule.MESSAGE),
            ).isFormattedAs("fun a(x: Int) {\n    val y = x\n\n    if (y > 1) {\n        run()\n    }\n\n    done()\n}\n")
    }

    @Test
    fun `이어지는 제어문 블록 사이는 한 번만 알린다`() {
        val code = "fun a(x: Int) {\n    try {\n        run()\n    } finally {\n        stop()\n    }\n    for (i in 1..x) {\n        run()\n    }\n}\n"
        controlRule(code)
            .hasLintViolation(7, 5, BlankLineAroundControlBlockRule.MESSAGE)
            .isFormattedAs(
                "fun a(x: Int) {\n    try {\n        run()\n    } finally {\n        stop()\n    }\n\n    for (i in 1..x) {\n        run()\n    }\n}\n",
            )
    }

    @Test
    fun `한 줄 제어문과 블록의 첫·마지막 문장과 식으로 쓴 제어문은 보지 않는다`() {
        val code = "fun a(x: Int): Int {\n    if (x > 1) {\n        run()\n    }\n}\n\n" +
            "fun b(x: Int): Int {\n    val y = x\n    if (y > 1) return 1\n    val z = if (y > 0) {\n        1\n    } else {\n        2\n    }\n    done(z)\n}\n"
        controlRule(code).hasNoLintViolations()
    }

    @Test
    fun `클래스 본문이 빈 줄 없이 시작하면 넣는다`() {
        classBodyRule("class A {\n    val a = 1\n}\n")
            .hasLintViolation(2, 5, ClassBodyFirstBlankLineRule.MESSAGE)
            .isFormattedAs("class A {\n\n    val a = 1\n}\n")
    }

    @Test
    fun `enum과 익명 object와 한 줄·빈 본문은 보지 않는다`() {
        val code = "enum class Color {\n    RED,\n}\n\nclass Empty {\n}\n\nclass One { val a = 1 }\n\n" +
            "val listener = object : Listener {\n    override fun on() {}\n}\n\nclass Ok {\n\n    val a = 1\n}\n"
        classBodyRule(code).hasNoLintViolations()
    }
}
