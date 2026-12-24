package com.media.bus.content.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.content.result.ContentResult
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException

private val IMAGE_KEY_INDEXES = listOf("uk_portfolio_image_key", "uk_portfolio_thumbnail_key", "uk_notice_image_image_key")

/** 쌓인 변경을 DB로 내보내고, 다른 행이 같은 이미지 키를 먼저 저장했으면 W0019로 알린다. 다른 위반은 원래 예외 그대로다 */
internal fun flushImageKeys() = flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { e ->
    if (e.violatesImageKey()) BusinessException(ContentResult.IMAGE_KEY_IN_USE, e) else throw e
}

/** 같은 항목이 먼저 저장돼 등록이 실패했을 수 있는 예외인지 본다 */
internal fun Exception.isDuplicate(): Boolean = when (this) {
    is ExposedSQLException -> sqlState == SQLSTATE_UNIQUE_VIOLATION
    is BusinessException -> result == ContentResult.IMAGE_KEY_IN_USE
    else -> false
}

/** SQL 문장과 값이 섞이지 않은 맨 안쪽 드라이버 예외의 메시지에서 제약 이름을 찾는다 */
private fun ExposedSQLException.violatesImageKey(): Boolean {
    val message = generateSequence(cause) { it.cause }.lastOrNull()?.message.orEmpty()

    return IMAGE_KEY_INDEXES.any { message.contains(it, ignoreCase = true) }
}
