package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtImportDirective

/** `REQUIRES_NEW` 전파를 쓰지 않는다. 바깥 트랜잭션의 DB 연결을 쥔 채 연결을 하나 더 꺼내 DB 동시 처리 제한을 넘는다. */
class NoRequiresNewRule : BusRule("no-requires-new") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.REFERENCE_EXPRESSION || node.text !in FORBIDDEN) return
        if (PsiTreeUtil.getParentOfType(node.psi, KtImportDirective::class.java) != null) return
        emit(node.startOffset, MESSAGE, false)
    }

    companion object {
        private val FORBIDDEN = setOf("REQUIRES_NEW", "PROPAGATION_REQUIRES_NEW")
        const val MESSAGE =
            "[bus:no-requires-new] REQUIRES_NEW 를 쓰지 않는다. 바깥 트랜잭션의 DB 연결을 쥔 채 연결을 하나 더 꺼내 " +
                "DB 동시 처리 제한(orderDatabase)을 넘는다. 따로 커밋해야 하면 바깥 트랜잭션이 끝난 뒤(Facade 등) " +
                "기본 @Transactional 메서드를 부른다. 참고: AdminMemberFacade, modules/common/AGENTS.md"
    }
}
