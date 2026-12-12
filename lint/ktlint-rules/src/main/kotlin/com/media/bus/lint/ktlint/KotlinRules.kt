package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtThrowExpression

/** 순수 Kotlin 프로젝트라 `@JvmStatic`·`@JvmField`를 쓰지 않는다. */
class NoJvmInteropRule : BusRule("no-jvm-interop") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.ANNOTATION_ENTRY) return
        if ((node.psi as? KtAnnotationEntry)?.shortName?.asString() !in FORBIDDEN) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        private val FORBIDDEN = setOf("JvmStatic", "JvmField")
        const val MESSAGE =
            "[bus:no-jvm-interop] @JvmStatic·@JvmField를 쓰지 않는다. 테스트의 @BeforeAll·@MethodSource는 클래스에 " +
                "@TestInstance(TestInstance.Lifecycle.PER_CLASS)를 붙이고 인스턴스 메서드로 둔다."
    }
}

/** Virtual Thread를 고정(pinning)시키는 `synchronized`를 쓰지 않는다. */
class NoSynchronizedRule : BusRule("no-synchronized") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        val violated = when (node.elementType) {
            ElementType.ANNOTATION_ENTRY -> (node.psi as? KtAnnotationEntry)?.shortName?.asString() == "Synchronized"
            ElementType.CALL_EXPRESSION -> {
                val call = node.psi as? KtCallExpression
                call?.calleeExpression?.text == "synchronized" &&
                    (call.parent as? KtDotQualifiedExpression)?.selectorExpression != call
            }
            else -> false
        }
        if (violated) emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE =
            "[bus:no-synchronized] synchronized·@Synchronized를 쓰지 않는다. ReentrantLock().withLock { } 을 쓴다."
    }
}

/** `!!`는 원인 없는 NPE를 만든다. nullable은 `?:`로 처리한다. */
class NoNotNullAssertionRule : BusRule("no-not-null-assertion") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.EXCLEXCL) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE =
            "[bus:no-not-null-assertion] !! 를 쓰지 않는다. main은 `?: throw BusinessException(XxxResult.Y)`나 `?: return`으로, " +
                "테스트는 assertNotNull(x)의 반환값이나 checkNotNull(x)로 푼다."
    }
}

/** 넓은 catch는 예외를 다시 던지거나 잡은 예외 객체를 로그에 넘겨야 한다. 메시지만 남기면 스택이 사라진다. */
class NoSwallowedBroadCatchRule : BusRule("no-swallowed-broad-catch") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CATCH) return
        val clause = node.psi as? KtCatchClause ?: return
        val parameter = clause.catchParameter ?: return
        if (parameter.typeReference?.text?.substringAfterLast('.') !in BROAD) return
        val body = clause.catchBody ?: return
        if (PsiTreeUtil.findChildOfType(body, KtThrowExpression::class.java) != null) return
        val name = parameter.name
        val logged = PsiTreeUtil.findChildrenOfType(body, KtCallExpression::class.java).any { call ->
            call.calleeExpression?.text in LOG_LEVELS &&
                call.valueArguments.any { (it.getArgumentExpression() as? KtNameReferenceExpression)?.getReferencedName() == name }
        }
        if (!logged) emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        private val BROAD = setOf("Exception", "Throwable", "RuntimeException")
        private val LOG_LEVELS = setOf("trace", "debug", "info", "warn", "error")
        const val MESSAGE =
            "[bus:no-swallowed-broad-catch] Exception·Throwable·RuntimeException을 잡았으면 다시 던지거나 예외 객체를 로그의 " +
                "마지막 인자로 넘긴다(log.warn(\"… key={}\", key, e)). e.message만 남기면 스택이 사라진다. 가능하면 구체 예외를 잡는다."
    }
}

/** `runCatching`은 Throwable 전체를 삼켜 실패를 성공처럼 보이게 한다. */
class NoRunCatchingRule : BusRule("no-run-catching") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CALL_EXPRESSION) return
        if ((node.psi as? KtCallExpression)?.calleeExpression?.text != "runCatching") return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE =
            "[bus:no-run-catching] runCatching을 쓰지 않는다. 실패할 수 있는 구체 예외만 try-catch로 잡거나 " +
                "toIntOrNull 같은 OrNull 함수를 쓴다."
    }
}

/** 코드성 enum은 `BaseEnum`을 구현하고 companion에 `fromName`을 둔다. `Result` 구현 enum은 대상이 아니다. */
class BaseEnumRule : BusRule("base-enum") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CLASS) return
        val klass = node.psi as? KtClass ?: return
        if (!klass.isEnum()) return
        val superTypes = klass.superTypeListEntries.map { it.text.substringBefore('<').substringAfterLast('.') }
        if ("Result" in superTypes) return
        val offset = klass.nameIdentifier?.node?.startOffset ?: node.startOffset
        if ("BaseEnum" !in superTypes) {
            emit(offset, BASE_ENUM_MESSAGE, false)
            return
        }
        val hasFromName = klass.companionObjects.any { companion ->
            companion.declarations.any { it is KtNamedFunction && it.name == "fromName" }
        }
        if (!hasFromName) emit(offset, FROM_NAME_MESSAGE, false)
    }

    companion object {
        const val BASE_ENUM_MESSAGE =
            "[bus:base-enum] 코드성 enum은 BaseEnum을 구현한다(override val displayName). " +
                "참고: modules/stop/src/main/kotlin/com/media/bus/stop/entity/enums/StopSource.kt"
        const val FROM_NAME_MESSAGE =
            "[bus:base-enum] companion object에 fromName을 둔다: fun fromName(name: String): X? = BaseEnum.fromName<X>(name). " +
                "참고: modules/stop/src/main/kotlin/com/media/bus/stop/entity/enums/StopSource.kt"
    }
}

/** Exposed Table은 스키마를 명시한다(`"auth.member"`). 모듈별 schema 격리가 깨지지 않게 한다. */
class TableSchemaRule : BusRule("table-schema") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.OBJECT_DECLARATION) return
        val declaration = node.psi as? KtObjectDeclaration ?: return
        if (declaration.isCompanion()) return
        val superCall = declaration.superTypeListEntries.filterIsInstance<KtSuperTypeCallEntry>()
            .firstOrNull { it.calleeExpression.text.substringBefore('<').endsWith("Table") } ?: return
        val name = superCall.valueArguments.firstOrNull()?.getArgumentExpression() as? KtStringTemplateExpression
        if (name != null && '.' in name.text) return
        emit(superCall.node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE =
            "[bus:table-schema] Exposed Table 이름에 스키마를 명시한다(UUIDTable(\"stop.stop\")). 스키마는 모듈별로 나뉜다" +
                "(auth·audit / stop / reservation / content / settlement)."
    }
}
