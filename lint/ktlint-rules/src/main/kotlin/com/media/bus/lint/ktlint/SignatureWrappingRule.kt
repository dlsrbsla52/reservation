package com.media.bus.lint.ktlint

import com.pinterest.ktlint.rule.engine.core.api.ElementType
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfig
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.MAX_LINE_LENGTH_PROPERTY
import com.pinterest.ktlint.rule.engine.core.api.ifAutocorrectAllowed
import com.pinterest.ktlint.rule.engine.core.api.upsertWhitespaceBeforeMe
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtParameterList

/** 클래스 주 생성자는 파라미터를 항상 한 줄에 하나씩 쓴다. 함수는 3개 이상이면 한 줄에 하나씩, 2개 이하면 줄 길이 안에서 한 줄에 쓴다. */
class SignatureWrappingRule : BusRule("signature-wrapping", setOf(MAX_LINE_LENGTH_PROPERTY)) {

    private var maxLineLength = Int.MAX_VALUE

    override fun beforeFirstNode(editorConfig: EditorConfig) {
        maxLineLength = editorConfig[MAX_LINE_LENGTH_PROPERTY]
    }

    override fun beforeVisitChildNodes(node: ASTNode, emit: Emit) {
        if (node.elementType != ElementType.VALUE_PARAMETER_LIST || node.treeParent?.elementType !in OWNERS) return
        val parameters = (node.psi as? KtParameterList)?.parameters?.map { it.node } ?: return
        if (parameters.isEmpty() || PsiTreeUtil.findChildOfType(node.psi, PsiComment::class.java) != null) return
        val closing = node.lastChildNode?.takeIf { it.elementType == ElementType.RPAR } ?: return
        val primaryConstructor = node.treeParent.elementType == ElementType.PRIMARY_CONSTRUCTOR
        if (primaryConstructor || parameters.size >= MULTILINE_FROM) {
            wrap(node, parameters, closing, if (primaryConstructor) CLASS_MESSAGE else MULTILINE_MESSAGE, emit)
        } else {
            join(node, parameters, closing, emit)
        }
    }

    private fun wrap(
        list: ASTNode,
        parameters: List<ASTNode>,
        closing: ASTNode,
        message: String,
        emit: Emit,
    ) {
        if ((parameters + closing).all { it.startsOnNewLine() }) return
        emit(list.startOffset, message, true).ifAutocorrectAllowed {
            val indent = list.lineIndent()
            parameters.forEach { it.upsertWhitespaceBeforeMe("\n$indent    ") }
            closing.upsertWhitespaceBeforeMe("\n$indent")
        }
    }

    private fun join(list: ASTNode, parameters: List<ASTNode>, closing: ASTNode, emit: Emit) {
        if ('\n' !in list.text || parameters.any { '\n' in it.text }) return
        val file = list.psi.containingFile.text
        val lineStart = file.lastIndexOf('\n', list.startOffset - 1) + 1
        val lineEnd = file.indexOf('\n', closing.startOffset).let { if (it < 0) file.length else it }
        val joined = parameters.joinToString(", ", "(", ")") { it.text }
        val length = (list.startOffset - lineStart) + joined.length + (lineEnd - closing.startOffset - 1)
        if (length > maxLineLength) return
        emit(list.startOffset, SINGLE_LINE_MESSAGE, true).ifAutocorrectAllowed {
            list.getChildren(null)
                .filter { it.elementType == ElementType.WHITE_SPACE }
                .forEach { list.removeChild(it) }
            closing.treePrev?.takeIf { it.elementType == ElementType.COMMA }?.let { list.removeChild(it) }
            parameters.drop(1).forEach { it.upsertWhitespaceBeforeMe(" ") }
        }
    }

    private fun ASTNode.startsOnNewLine(): Boolean =
        treePrev?.let { it.elementType == ElementType.WHITE_SPACE && '\n' in it.text } == true

    private fun ASTNode.lineIndent(): String {
        val file = psi.containingFile.text
        val lineStart = file.lastIndexOf('\n', startOffset - 1) + 1
        return file.substring(lineStart).takeWhile { it == ' ' || it == '\t' }
    }

    companion object {
        private const val MULTILINE_FROM = 3
        private val OWNERS = setOf(ElementType.FUN, ElementType.PRIMARY_CONSTRUCTOR, ElementType.SECONDARY_CONSTRUCTOR)
        const val CLASS_MESSAGE =
            "[bus:signature-wrapping] 클래스 주 생성자는 파라미터 개수와 관계없이 한 줄에 하나씩 쓰고, 닫는 괄호는 단독 줄에 둔다."
        const val MULTILINE_MESSAGE =
            "[bus:signature-wrapping] 함수 파라미터가 3개 이상이면 여는 괄호 뒤에서 줄을 바꿔 한 줄에 하나씩 쓰고, 닫는 괄호는 단독 줄에 둔다."
        const val SINGLE_LINE_MESSAGE =
            "[bus:signature-wrapping] 함수 파라미터가 2개 이하이고 줄 길이 안에 들어가면 한 줄에 쓴다."
    }
}
