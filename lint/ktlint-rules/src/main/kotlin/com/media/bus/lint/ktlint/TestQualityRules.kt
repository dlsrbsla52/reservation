package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtValueArgument

/** `relaxed = true` 목은 스텁하지 않은 호출에 기본값을 돌려줘 잘못된 협력도 통과시킨다. */
class NoRelaxedMockRule : BusRule("no-relaxed-mock") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.VALUE_ARGUMENT) return
        val argument = node.psi as? KtValueArgument ?: return
        if (argument.getArgumentName()?.asName?.asString() != "relaxed") return
        if (argument.getArgumentExpression()?.text != "true") return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        const val MESSAGE =
            "[bus:no-relaxed-mock] mockk(relaxed = true)를 쓰지 않는다. 필요한 호출만 every { } 로 스텁하고, " +
                "Unit 함수만 풀어 주려면 relaxUnitFun = true 를 쓴다."
    }
}

/** 테스트 메서드는 검증(assert·verify·expect 등)을 하나 이상 가진다. 같은 파일의 검증 도우미 호출도 인정한다. */
class TestHasAssertionRule : BusRule("test-has-assertion") {

    private var helpers: Set<String> = emptySet()

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType == ElementType.FILE) {
            helpers = assertionHelpers(node.psi as KtFile)
            return
        }
        if (node.elementType != ElementType.FUN) return
        val function = node.psi as? KtNamedFunction ?: return
        if (function.annotationEntries.none { it.shortName?.asString() in TEST_ANNOTATIONS }) return
        if (function.asserts(helpers)) return
        emit(function.nameIdentifier?.node?.startOffset ?: node.startOffset, MESSAGE, false)
    }

    private fun assertionHelpers(file: KtFile): Set<String> {
        val functions = PsiTreeUtil.findChildrenOfType(file, KtNamedFunction::class.java)
            .filter { function -> function.annotationEntries.none { it.shortName?.asString() in TEST_ANNOTATIONS } }
        val found = mutableSetOf<String>()
        do {
            val added = functions.filter { it.name != null && it.name !in found && it.asserts(found) }.mapNotNull { it.name }
            found += added
        } while (added.isNotEmpty())
        return found
    }

    private fun KtNamedFunction.asserts(helpers: Set<String>): Boolean =
        PsiTreeUtil.findChildrenOfType(this, KtNameReferenceExpression::class.java).any {
            val name = it.getReferencedName()
            name in helpers || ASSERTION.containsMatchIn(name)
        }

    companion object {
        private val TEST_ANNOTATIONS = setOf("Test", "ParameterizedTest", "RepeatedTest", "TestFactory")
        private val ASSERTION = Regex("^(assert|verify|coVerify|confirmVerified|expect|should|fail|andExpect)")
        const val MESSAGE =
            "[bus:test-has-assertion] 테스트 메서드에 검증이 없다. assertThat·assertEquals·assertThrows·verify 등으로 " +
                "결과나 협력을 검증한다."
    }
}
