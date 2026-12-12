package com.media.bus.lint.ktlint

import com.pinterest.ktlint.test.KtLintAssertThat.Companion.assertThatRule
import com.pinterest.ktlint.test.LintViolation
import org.junit.jupiter.api.Test

class SpringRulesTest {

    private val transactionalRule = assertThatRule { TransactionalProxyRule() }
    private val injectionRule = assertThatRule { NoFieldInjectionRule() }
    private val useSiteRule = assertThatRule { ValidationUseSiteRule() }
    private val requestBodyRule = assertThatRule { RequestBodyValidRule() }
    private val controllerRule = assertThatRule { ControllerContractRule() }
    private val adapterRule = assertThatRule { AdapterContractRule() }

    @Test
    fun `private 함수의 @Transactional은 위반이다`() {
        transactionalRule("class A {\n    @Transactional\n    private fun save() {}\n}\n")
            .hasLintViolationWithoutAutoCorrect(3, 17, TransactionalProxyRule.PRIVATE_MESSAGE)
    }

    @Test
    fun `트랜잭션 없는 메서드가 같은 클래스의 @Transactional 메서드를 부르면 위반이다`() {
        val code = "class A {\n    fun entry() {\n        save()\n    }\n\n    @Transactional\n    fun save() {}\n}\n"
        transactionalRule(code).hasLintViolationWithoutAutoCorrect(3, 9, TransactionalProxyRule.SELF_MESSAGE)
    }

    @Test
    fun `this로 부르는 자기 호출도 위반이다`() {
        val code = "class A {\n    fun entry() {\n        this.save()\n    }\n\n    @Transactional\n    fun save() {}\n}\n"
        transactionalRule(code).hasLintViolationWithoutAutoCorrect(3, 14, TransactionalProxyRule.SELF_MESSAGE)
    }

    @Test
    fun `트랜잭션 안에서 부르거나 다른 빈의 메서드를 부르면 통과한다`() {
        val code = "class A(private val other: B) {\n    @Transactional\n    fun entry() {\n        save()\n    }\n\n" +
            "    fun plain() {\n        other.save()\n    }\n\n    @Transactional\n    fun save() {}\n}\n"
        transactionalRule(code).hasNoLintViolations()
    }

    @Test
    fun `프로퍼티에 @Autowired를 붙이면 위반이다`() {
        injectionRule("class A {\n    @Autowired\n    lateinit var b: B\n}\n")
            .hasLintViolationWithoutAutoCorrect(2, 5, NoFieldInjectionRule.MESSAGE)
    }

    @Test
    fun `생성자 주입은 통과한다`() {
        injectionRule("class A(@Autowired private val b: B)\n").hasNoLintViolations()
    }

    @Test
    fun `생성자 프로퍼티의 검증 어노테이션에 field 접두가 없으면 위반이다`() {
        useSiteRule("data class R(\n    @NotBlank val name: String,\n    @field:NotBlank val title: String,\n)\n")
            .hasLintViolationWithoutAutoCorrect(2, 5, ValidationUseSiteRule.MESSAGE)
    }

    @Test
    fun `함수 파라미터의 @Valid는 보지 않는다`() {
        useSiteRule("fun a(@Valid @RequestBody r: R) {}\n").hasNoLintViolations()
    }

    @Test
    fun `@RequestBody에 @Valid가 없으면 위반이다`() {
        requestBodyRule("fun a(@RequestBody r: R) {}\n")
            .hasLintViolationWithoutAutoCorrect(1, 7, RequestBodyValidRule.MESSAGE)
    }

    @Test
    fun `@Valid @RequestBody는 통과한다`() {
        requestBodyRule("fun a(@Valid @RequestBody r: R, @RequestParam q: String) {}\n").hasNoLintViolations()
    }

    @Test
    fun `컨트롤러의 Repository 주입과 ApiResponse 아닌 반환과 try-catch는 위반이다`() {
        val code = "@RestController\nclass C(private val repo: StopRepository) {\n    @GetMapping\n    fun list(): List<String> {\n" +
            "        try {\n            return repo.all()\n        } catch (e: IllegalStateException) {\n            return emptyList()\n        }\n    }\n}\n"
        controllerRule(code).hasLintViolationsWithoutAutoCorrect(
            LintViolation(2, 9, ControllerContractRule.REPOSITORY_MESSAGE),
            LintViolation(4, 9, ControllerContractRule.RESPONSE_MESSAGE),
            LintViolation(5, 9, ControllerContractRule.TRY_MESSAGE),
        )
    }

    @Test
    fun `Service를 받아 ApiResponse를 돌려주는 컨트롤러와 일반 클래스는 통과한다`() {
        val code = "@RestController\nclass C(private val service: StopService) {\n    @GetMapping\n" +
            "    fun list(): ApiResponse<List<String>> = ApiResponse.success(service.all())\n}\n\n" +
            "class Plain(private val repo: StopRepository) {\n    fun list(): List<String> = repo.all()\n}\n"
        controllerRule(code).hasNoLintViolations()
    }

    @Test
    fun `어댑터의 @Transactional과 repository import는 위반이다`() {
        val code = "package com.media.bus.app.adapter\n\nimport com.media.bus.stop.repository.StopRepository\n\n" +
            "class A {\n    @Transactional\n    fun a() {}\n}\n"
        adapterRule(code).hasLintViolationsWithoutAutoCorrect(
            LintViolation(3, 1, AdapterContractRule.REPOSITORY_MESSAGE),
            LintViolation(6, 5, AdapterContractRule.TRANSACTIONAL_MESSAGE),
        )
    }

    @Test
    fun `어댑터 패키지가 아니면 보지 않는다`() {
        val code = "package com.media.bus.stop.service\n\nimport com.media.bus.stop.repository.StopRepository\n\n" +
            "class A {\n    @Transactional\n    fun a() {}\n}\n"
        adapterRule(code).hasNoLintViolations()
    }
}
