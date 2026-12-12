package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.editorconfig.MAX_LINE_LENGTH_PROPERTY
import com.pinterest.ktlint.test.KtLintAssertThat.Companion.assertThatRule
import org.junit.jupiter.api.Test

class SignatureWrappingRuleTest {

    private val rule = assertThatRule { SignatureWrappingRule() }

    @Test
    fun `파라미터가 3개인 한 줄 함수는 한 줄에 하나씩 나눈다`() {
        rule("class A {\n    fun a(x: Int, y: Int, z: Int): Int = x\n}\n")
            .hasLintViolation(2, 10, SignatureWrappingRule.MULTILINE_MESSAGE)
            .isFormattedAs("class A {\n    fun a(\n        x: Int,\n        y: Int,\n        z: Int\n    ): Int = x\n}\n")
    }

    @Test
    fun `여러 줄이어도 한 줄에 둘 이상 있으면 나눈다`() {
        rule("class A(\n    val x: Int, val y: Int,\n    val z: Int,\n)\n")
            .hasLintViolation(1, 8, SignatureWrappingRule.CLASS_MESSAGE)
            .isFormattedAs("class A(\n    val x: Int,\n    val y: Int,\n    val z: Int,\n)\n")
    }

    @Test
    fun `함수 파라미터가 2개 이하이고 줄 길이 안이면 한 줄로 합치고 주 생성자는 그대로 둔다`() {
        rule("class A(\n    private val x: Int,\n    private val y: Int,\n) {\n    fun a(\n        x: Int,\n    ) {}\n}\n")
            .hasLintViolation(5, 10, SignatureWrappingRule.SINGLE_LINE_MESSAGE)
            .isFormattedAs("class A(\n    private val x: Int,\n    private val y: Int,\n) {\n    fun a(x: Int) {}\n}\n")
    }

    @Test
    fun `주 생성자는 파라미터가 하나여도 한 줄에 하나씩 나눈다`() {
        rule("class A(private val x: Int) {\n    data class Pass(val key: String, val token: String?)\n}\n")
            .hasLintViolations(
                com.pinterest.ktlint.test.LintViolation(1, 8, SignatureWrappingRule.CLASS_MESSAGE),
                com.pinterest.ktlint.test.LintViolation(2, 20, SignatureWrappingRule.CLASS_MESSAGE),
            ).isFormattedAs(
                "class A(\n    private val x: Int\n) {\n    data class Pass(\n        val key: String,\n        val token: String?\n    )\n}\n",
            )
    }

    @Test
    fun `보조 생성자는 함수와 같은 기준을 따른다`() {
        rule("class A {\n    constructor(x: Int, y: Int)\n}\n").hasNoLintViolations()
    }

    @Test
    fun `합치면 줄 길이를 넘거나 파라미터가 여러 줄이면 그대로 둔다`() {
        val code = "class A(\n    private val firstDependency: First,\n    private val second: Second,\n)\n\n" +
            "data class R(\n    @field:NotBlank\n    val name: String,\n)\n"
        rule(code).withEditorConfigOverride(MAX_LINE_LENGTH_PROPERTY to 40).hasNoLintViolations()
    }

    @Test
    fun `이미 규칙에 맞는 선언과 람다·함수 타입은 보지 않는다`() {
        val code = "fun a(x: Int, y: Int) = x\n\nfun b(\n    x: Int,\n    y: Int,\n    z: Int,\n) = x\n\n" +
            "val c: (Int, Int, Int) -> Int = { x, y, z -> x }\n"
        rule(code).hasNoLintViolations()
    }
}
