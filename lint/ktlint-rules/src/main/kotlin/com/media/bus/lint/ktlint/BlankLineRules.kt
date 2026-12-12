package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import com.pinterest.ktlint.rule.engine.core.api.ifAutocorrectAllowed
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.impl.source.tree.LeafElement
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtObjectDeclaration

private fun ASTNode.isWhitespace(): Boolean = elementType == ElementType.WHITE_SPACE

private fun ASTNode.newlines(): Int = text.count { it == '\n' }

/** 블록 안 문장 바로 앞의 공백을 돌려준다. 문장에 붙은 주석은 문장의 일부로 본다. 블록의 첫 문장이면 null이다. */
private fun ASTNode.gapBeforeStatement(): ASTNode? {
    var anchor = this
    while (true) {
        val gap = anchor.treePrev?.takeIf { it.isWhitespace() } ?: return null
        val before = gap.treePrev ?: return null
        if (before.elementType == ElementType.LBRACE || before.elementType == ElementType.ARROW) return null
        if (before.psi is PsiComment && gap.newlines() <= 1) {
            anchor = before
            continue
        }
        return gap
    }
}

/** 공백이 줄바꿈 하나뿐이면 빈 줄이 없는 것이다. 같은 줄에 이어 쓴 경우(줄바꿈 0)는 보지 않는다. */
private fun ASTNode.lacksBlankLine(): Boolean = newlines() == 1

private fun ASTNode.insertBlankLine() {
    (this as LeafElement).rawReplaceWithText("\n\n" + text.substringAfterLast('\n'))
}

private fun ASTNode.isStatementInBlock(): Boolean = treeParent?.elementType == ElementType.BLOCK

/** `return` 문이 블록의 첫 문장이 아니면 앞에 빈 줄을 둔다. `if (x) return`, `?: return`처럼 식 안에 든 return은 보지 않는다. */
class BlankLineBeforeReturnRule : BusRule("blank-line-before-return") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.RETURN || !node.isStatementInBlock()) return
        val gap = node.gapBeforeStatement() ?: return
        if (!gap.lacksBlankLine()) return
        emit(node.startOffset, MESSAGE, true).ifAutocorrectAllowed { gap.insertBlankLine() }
    }

    companion object {
        const val MESSAGE = "[bus:blank-line-before-return] return 문 앞에 빈 줄을 하나 둔다(블록의 첫 문장이면 두지 않는다)."
    }
}

/** 여러 줄 제어문 블록(if·for·while·do·try·when)은 블록의 첫·마지막 문장이 아니면 앞뒤에 빈 줄을 둔다. */
class BlankLineAroundControlBlockRule : BusRule("blank-line-around-control-block") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (!node.isControlBlock()) return
        node.gapBeforeStatement()?.takeIf { it.lacksBlankLine() }?.let { gap ->
            emit(node.startOffset, MESSAGE, true).ifAutocorrectAllowed { gap.insertBlankLine() }
        }
        val gap = node.treeNext?.takeIf { it.isWhitespace() } ?: return
        val next = gap.treeNext ?: return
        if (next.elementType == ElementType.RBRACE || next.elementType == ElementType.RETURN || next.isControlBlock()) return
        if (!gap.lacksBlankLine()) return
        emit(next.startOffset, MESSAGE, true).ifAutocorrectAllowed { gap.insertBlankLine() }
    }

    private fun ASTNode.isControlBlock(): Boolean = elementType in CONTROLS && isStatementInBlock() && '\n' in text

    companion object {
        private val CONTROLS = setOf(
            ElementType.IF, ElementType.FOR, ElementType.WHILE, ElementType.DO_WHILE, ElementType.TRY, ElementType.WHEN,
        )
        const val MESSAGE =
            "[bus:blank-line-around-control-block] 여러 줄 제어문 블록(if·for·while·try·when) 앞뒤에 빈 줄을 하나 둔다" +
                "(블록의 첫·마지막 문장이면 두지 않는다)."
    }
}

/** 클래스·object·interface 본문은 빈 줄 하나로 시작한다. enum 클래스, 익명 object, 한 줄 본문은 보지 않는다. */
class ClassBodyFirstBlankLineRule : BusRule("class-body-first-blank-line") {

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.CLASS_BODY) return
        when (val owner = node.treeParent?.psi) {
            is KtClass -> if (owner.isEnum()) return
            is KtObjectDeclaration -> if (owner.isObjectLiteral()) return
            else -> return
        }
        val gap = node.firstChildNode?.takeIf { it.elementType == ElementType.LBRACE }?.treeNext ?: return
        if (!gap.isWhitespace() || !gap.lacksBlankLine()) return
        val first = gap.treeNext ?: return
        if (first.elementType == ElementType.RBRACE) return
        emit(first.startOffset, MESSAGE, true).ifAutocorrectAllowed { gap.insertBlankLine() }
    }

    companion object {
        const val MESSAGE = "[bus:class-body-first-blank-line] 클래스 본문은 여는 중괄호 뒤 빈 줄 하나로 시작한다."
    }
}
