package com.media.bus.lint.ktlint

import com.pinterest.ktlint.test.KtLintAssertThat.Companion.assertThatRule
import com.pinterest.ktlint.test.LintViolation
import org.junit.jupiter.api.Test

class KotlinRulesTest {

    private val jvmRule = assertThatRule { NoJvmInteropRule() }
    private val synchronizedRule = assertThatRule { NoSynchronizedRule() }
    private val notNullRule = assertThatRule { NoNotNullAssertionRule() }
    private val catchRule = assertThatRule { NoSwallowedBroadCatchRule() }
    private val runCatchingRule = assertThatRule { NoRunCatchingRule() }
    private val enumRule = assertThatRule { BaseEnumRule() }
    private val tableRule = assertThatRule { TableSchemaRule() }

    @Test
    fun `@JvmStatic은 위반이다`() {
        jvmRule("object A {\n    @JvmStatic\n    fun a() {}\n}\n")
            .hasLintViolationWithoutAutoCorrect(2, 5, NoJvmInteropRule.MESSAGE)
    }

    @Test
    fun `synchronized 블록과 @Synchronized는 위반이다`() {
        synchronizedRule("@Synchronized\nfun a(lock: Any) {\n    synchronized(lock) {}\n}\n").hasLintViolationsWithoutAutoCorrect(
            LintViolation(1, 1, NoSynchronizedRule.MESSAGE),
            LintViolation(3, 5, NoSynchronizedRule.MESSAGE),
        )
    }

    @Test
    fun `ReentrantLock withLock은 통과한다`() {
        synchronizedRule("fun a(lock: ReentrantLock) {\n    lock.withLock {}\n}\n").hasNoLintViolations()
    }

    @Test
    fun `!! 는 위반이다`() {
        notNullRule("fun a(x: String?) = x!!.length\n").hasLintViolationWithoutAutoCorrect(1, 22, NoNotNullAssertionRule.MESSAGE)
    }

    @Test
    fun `넓은 catch가 메시지만 로그에 남기면 위반이다`() {
        val code = "fun a() {\n    try {\n        run()\n    } catch (e: Exception) {\n        log.warn(\"실패: {}\", e.message)\n    }\n}\n"
        catchRule(code).hasLintViolationWithoutAutoCorrect(4, 7, NoSwallowedBroadCatchRule.MESSAGE)
    }

    @Test
    fun `넓은 catch가 예외 객체를 로그에 넘기거나 다시 던지면 통과한다`() {
        val code = "fun a() {\n    try {\n        run()\n    } catch (e: Exception) {\n        log.warn(\"실패\", e)\n    }\n" +
            "    try {\n        run()\n    } catch (e: Throwable) {\n        throw ServiceException(CommonResult.ERROR, e)\n    }\n}\n"
        catchRule(code).hasNoLintViolations()
    }

    @Test
    fun `구체 예외를 잡으면 보지 않는다`() {
        catchRule("fun a(): Int? = try {\n    run()\n} catch (_: NumberFormatException) {\n    null\n}\n").hasNoLintViolations()
    }

    @Test
    fun `runCatching은 위반이다`() {
        runCatchingRule("fun a(v: String) = runCatching { v.toInt() }.getOrNull()\n")
            .hasLintViolationWithoutAutoCorrect(1, 20, NoRunCatchingRule.MESSAGE)
    }

    @Test
    fun `BaseEnum을 구현하지 않은 enum은 위반이다`() {
        enumRule("enum class Color {\n    RED,\n}\n").hasLintViolationWithoutAutoCorrect(1, 12, BaseEnumRule.BASE_ENUM_MESSAGE)
    }

    @Test
    fun `fromName이 없는 BaseEnum은 위반이다`() {
        enumRule("enum class Color(override val displayName: String) : BaseEnum {\n    RED(\"빨강\"),\n}\n")
            .hasLintViolationWithoutAutoCorrect(1, 12, BaseEnumRule.FROM_NAME_MESSAGE)
    }

    @Test
    fun `fromName을 가진 BaseEnum과 Result enum은 통과한다`() {
        val code = "enum class Color(override val displayName: String) : BaseEnum {\n    RED(\"빨강\"),\n    ;\n\n" +
            "    companion object {\n        fun fromName(name: String): Color? = BaseEnum.fromName<Color>(name)\n    }\n}\n\n" +
            "enum class StopResult(val code: String) : Result {\n    OK(\"1\"),\n}\n"
        enumRule(code).hasNoLintViolations()
    }

    @Test
    fun `스키마 없는 Exposed Table 이름은 위반이다`() {
        tableRule("object StopTable : UUIDTable(\"stop\")\n").hasLintViolationWithoutAutoCorrect(1, 20, TableSchemaRule.MESSAGE)
    }

    @Test
    fun `스키마를 명시한 Table과 Table이 아닌 object는 통과한다`() {
        tableRule("object StopTable : UUIDTable(\"stop.stop\")\n\nobject Holder : Base(\"x\")\n").hasNoLintViolations()
    }
}
