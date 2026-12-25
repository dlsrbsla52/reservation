package com.media.bus.iam.support

import java.util.*

/** 이메일을 저장하고 비교할 때 쓰는 값(앞뒤 공백 없는 소문자)으로 바꾼다 */
fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

/** 대소문자만 다른 후보 중 입력과 글자가 같은 것을 고른다. 같은 것이 없으면 후보가 하나일 때만 그 후보다 */
fun <T : Any> pickByEmail(
    candidates: List<T>,
    email: String,
    emailOf: (T) -> String,
): T? {
    val typed = email.trim()

    return candidates.firstOrNull { emailOf(it) == typed } ?: candidates.singleOrNull()
}
