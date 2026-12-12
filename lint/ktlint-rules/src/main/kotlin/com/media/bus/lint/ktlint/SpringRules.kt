package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTryExpression

/** `@Transactional`이 프록시를 거치지 않아 조용히 무시되는 두 형태(private 함수, 같은 클래스 안 호출)를 막는다. */
class TransactionalProxyRule : BusRule("transactional-proxy") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CLASS) return
        val klass = node.psi as? KtClass ?: return
        val functions = klass.declarations.filterIsInstance<KtNamedFunction>()
        val (transactional, plain) = functions.partition { it.hasAnnotation("Transactional") }
        transactional.filter { it.hasModifier(KtTokens.PRIVATE_KEYWORD) }.forEach {
            emit(it.nameIdentifier?.node?.startOffset ?: it.node.startOffset, PRIVATE_MESSAGE, false)
        }
        if (klass.hasAnnotation("Transactional")) return
        val names = transactional.mapNotNull { it.name }.toSet() - plain.mapNotNull { it.name }.toSet()
        if (names.isEmpty()) return
        plain.forEach { function ->
            PsiTreeUtil.findChildrenOfType(function, KtCallExpression::class.java)
                .filter { it.calleeExpression?.text in names && it.isCallOnThis() }
                .forEach { emit(it.node.startOffset, SELF_MESSAGE, false) }
        }
    }

    private fun KtCallExpression.isCallOnThis(): Boolean {
        val qualified = parent as? KtDotQualifiedExpression ?: return true
        if (qualified.selectorExpression != this) return true
        return qualified.receiverExpression is KtThisExpression
    }

    companion object {
        const val PRIVATE_MESSAGE =
            "[bus:transactional-proxy] private 함수의 @Transactional은 프록시가 가로채지 못해 무시된다. " +
                "공개 진입 메서드에 붙이고 private 함수는 그 안에서 부른다."
        const val SELF_MESSAGE =
            "[bus:transactional-proxy] 같은 클래스의 @Transactional 메서드를 트랜잭션 없는 메서드에서 부르면 프록시를 거치지 않아 " +
                "트랜잭션이 열리지 않는다. 호출하는 쪽을 다른 빈(Facade)으로 옮기거나 진입 메서드에 @Transactional을 붙인다. " +
                "참고: modules/iam/src/main/kotlin/com/media/bus/iam/admin/facade/AdminMemberFacade.kt"
    }
}

/** 의존성은 생성자로 받는다. 프로퍼티에 `@Autowired` 등을 붙이는 필드 주입을 막는다. */
class NoFieldInjectionRule : BusRule("no-field-injection") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.ANNOTATION_ENTRY) return
        val entry = node.psi as? KtAnnotationEntry ?: return
        if (entry.shortName?.asString() !in INJECTIONS) return
        if (PsiTreeUtil.getParentOfType(entry, KtProperty::class.java, KtNamedFunction::class.java, KtParameter::class.java) !is KtProperty) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        private val INJECTIONS = setOf("Autowired", "Inject", "Resource")
        const val MESSAGE =
            "[bus:no-field-injection] 필드 주입을 쓰지 않는다. 주 생성자의 private val 파라미터로 받는다(Spring 권장: 생성자 주입)."
    }
}

/** Bean Validation 어노테이션은 `@field:`를 붙여야 검증된다. 접두가 없으면 생성자 파라미터에만 붙어 조용히 무시된다. */
class ValidationUseSiteRule : BusRule("validation-use-site") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.ANNOTATION_ENTRY) return
        val entry = node.psi as? KtAnnotationEntry ?: return
        if (entry.useSiteTarget != null || entry.shortName?.asString() !in CONSTRAINTS) return
        val parameter = PsiTreeUtil.getParentOfType(entry, KtParameter::class.java, KtNamedFunction::class.java, KtProperty::class.java)
            as? KtParameter ?: return
        if (!parameter.hasValOrVar()) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        private val CONSTRAINTS = setOf(
            "NotNull", "NotBlank", "NotEmpty", "Size", "Min", "Max", "Pattern", "Email", "Positive", "PositiveOrZero",
            "Negative", "NegativeOrZero", "Past", "PastOrPresent", "Future", "FutureOrPresent", "Digits", "DecimalMin",
            "DecimalMax", "AssertTrue", "AssertFalse", "Valid",
        )
        const val MESSAGE =
            "[bus:validation-use-site] 생성자 프로퍼티의 검증 어노테이션에는 @field: 를 붙인다(@field:NotBlank). " +
                "접두가 없으면 생성자 파라미터에만 붙어 검증되지 않는다."
    }
}

/** `@RequestBody` 파라미터에는 `@Valid`를 함께 붙인다. 빠지면 DTO의 검증 어노테이션이 실행되지 않는다. */
class RequestBodyValidRule : BusRule("request-body-valid") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.VALUE_PARAMETER) return
        val parameter = node.psi as? KtParameter ?: return
        val names = parameter.annotationEntries.mapNotNull { it.shortName?.asString() }
        if ("RequestBody" !in names || names.any { it == "Valid" || it == "Validated" }) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE = "[bus:request-body-valid] @RequestBody 파라미터에 @Valid를 함께 붙인다(@Valid @RequestBody request: X)."
    }
}

/** 컨트롤러는 try-catch를 쓰지 않고, Repository를 직접 받지 않고, 핸들러는 `ApiResponse<T>`를 돌려준다. */
class ControllerContractRule : BusRule("controller-contract") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CLASS) return
        val klass = node.psi as? KtClass ?: return
        if (!klass.hasAnnotation("RestController") && !klass.hasAnnotation("Controller")) return
        PsiTreeUtil.findChildrenOfType(klass, KtTryExpression::class.java)
            .forEach { emit(it.node.startOffset, TRY_MESSAGE, false) }
        klass.primaryConstructorParameters
            .filter { it.typeReference?.text?.endsWith("Repository") == true }
            .forEach { emit(it.node.startOffset, REPOSITORY_MESSAGE, false) }
        klass.declarations.filterIsInstance<KtNamedFunction>()
            .filter { function -> function.annotationEntries.any { it.shortName?.asString()?.endsWith("Mapping") == true } }
            .filter { it.typeReference?.text?.startsWith("ApiResponse<") != true }
            .forEach { emit(it.nameIdentifier?.node?.startOffset ?: it.node.startOffset, RESPONSE_MESSAGE, false) }
    }

    companion object {
        const val TRY_MESSAGE =
            "[bus:controller-contract] 컨트롤러에서 try-catch를 쓰지 않는다. 예외는 BusinessException·ServiceException으로 던지고 " +
                "common의 ExceptionAdvisor에 맡긴다."
        const val REPOSITORY_MESSAGE =
            "[bus:controller-contract] 컨트롤러는 Repository를 직접 받지 않는다. Service·Facade를 거친다."
        const val RESPONSE_MESSAGE =
            "[bus:controller-contract] 핸들러는 반환 타입을 ApiResponse<T>로 명시한다(ApiResponse.success(data)). " +
                "참고: modules/common/AGENTS.md 응답 구조"
    }
}

/** `app` 어댑터는 제공 모듈의 Service·Facade만 부른다. `@Transactional`을 붙이거나 repository 패키지를 import하지 않는다. */
class AdapterContractRule : BusRule("adapter-contract") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        val file = node.psi.containingFile as? KtFile ?: return
        if (!file.packageFqName.asString().startsWith(ADAPTER_PACKAGE)) return
        when (node.elementType) {
            ElementType.ANNOTATION_ENTRY ->
                if ((node.psi as? KtAnnotationEntry)?.shortName?.asString() == "Transactional") {
                    emit(node.startOffset, TRANSACTIONAL_MESSAGE, false)
                }
            ElementType.IMPORT_DIRECTIVE ->
                if (".repository." in node.text) emit(node.startOffset, REPOSITORY_MESSAGE, false)
        }
    }

    companion object {
        private const val ADAPTER_PACKAGE = "com.media.bus.app.adapter"
        const val TRANSACTIONAL_MESSAGE =
            "[bus:adapter-contract] 어댑터에 @Transactional을 붙이지 않는다. 트랜잭션은 제공 모듈의 Service·Facade가 연다."
        const val REPOSITORY_MESSAGE =
            "[bus:adapter-contract] 어댑터는 제공 모듈의 Repository를 받지 않는다. 공개 진입점(Service·Facade)만 부른다."
    }
}

internal fun KtClass.hasAnnotation(name: String): Boolean = annotationEntries.any { it.shortName?.asString() == name }

internal fun KtNamedFunction.hasAnnotation(name: String): Boolean = annotationEntries.any { it.shortName?.asString() == name }
