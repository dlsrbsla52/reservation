package com.media.bus.common.logging

import java.net.URLDecoder

/**
 * ## 접근 로그에 남길 본문·쿼리스트링의 민감한 값을 가린다
 *
 * 본문은 2KB에서 잘려 깨진 JSON이 정상 입력이므로 JSON 파서를 쓰지 않는다.
 */
internal object LogMasker {

    // 마스킹 대상 키워드 (대소문자 무시). 필드명에 키워드가 **포함**되면 마스킹한다.
    // 정확 일치로 두면 newPassword·currentPassword(비밀번호 변경)처럼 변형된 필드명이 평문으로 남는다.
    // token 하나로 accessToken·refreshToken(로그인/갱신 응답)도 가린다. tokenType 처럼 민감하지 않은 필드도
    // 함께 가려지지만, 새 필드를 놓쳐 비밀번호가 남는 쪽보다 낫다.
    private val SENSITIVE_KEYWORDS = listOf("password", "token")
    private const val MASKED = "***"

    // 키 인식과 민감 여부 판단을 분리하여 긴 키에서 정규식 백트래킹을 막는다.
    private val JSON_FIELD_PATTERN = Regex("\"([A-Za-z0-9_-]++)\"\\s*+:\\s*+")

    /**
     * JSON 및 form-urlencoded 두 가지 포맷의 민감 필드를 모두 마스킹.
     * 두 패턴을 순차 적용하므로 혼합 페이로드(예: JSON 내 일부가 url-encoded)도 보호.
     */
    fun maskSensitive(body: String): String {
        val result = StringBuilder(body.length)
        var cursor = 0
        var match = JSON_FIELD_PATTERN.find(body)

        while (match != null) {
            if (isSensitiveKey(match.groupValues[1])) {
                result.append(body, cursor, match.range.first)
                result.append('"').append(match.groupValues[1]).append("\":\"$MASKED\"")
                cursor = jsonValueEnd(body, match.range.last + 1)
                match = JSON_FIELD_PATTERN.find(body, cursor)
            } else {
                match = match.next()
            }
        }

        result.append(body, cursor, body.length)

        return maskQueryString(result.toString())
    }

    /** 필드명이 민감한 쿼리 값만 가린다. */
    fun maskQueryString(query: String): String =
        query.split('&').joinToString("&") { field ->
            val separator = field.indexOf('=')

            if (separator < 0) field
            else {
                val key = field.substring(0, separator)
                val decodedKey = try {
                    URLDecoder.decode(key, Charsets.UTF_8)
                } catch (_: IllegalArgumentException) {
                    key
                }
                if (isSensitiveKey(decodedKey)) "$key=$MASKED" else field
            }
        }

    /** 키만 남기고 값을 모두 가린다. `=`가 없는 조각은 어디까지가 검색어인지 알 수 없어 통째로 가린다. */
    fun maskAllQueryValues(query: String): String =
        query.split('&').joinToString("&") { field ->
            val separator = field.indexOf('=')
            if (separator < 0) MASKED else "${field.substring(0, separator)}=$MASKED"
        }

    /** 닫히지 않은 문자열은 캐시 끝까지 가린다. 객체·배열도 값 전체를 한 번만 순회한다. */
    private fun jsonValueEnd(body: String, start: Int): Int {
        var quoted = false
        var escaped = false
        var depth = 0

        for (index in start until body.length) {
            val char = body[index]

            if (quoted) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') {
                    quoted = false
                    if (depth == 0) return index + 1
                }
            } else {
                when (char) {
                    '"' -> quoted = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        if (depth == 0) return index
                        depth--
                        if (depth == 0) return index + 1
                    }
                    ',' -> if (depth == 0) return index
                }
            }
        }

        return body.length
    }

    private fun isSensitiveKey(key: String): Boolean =
        SENSITIVE_KEYWORDS.any { key.contains(it, ignoreCase = true) }
}
