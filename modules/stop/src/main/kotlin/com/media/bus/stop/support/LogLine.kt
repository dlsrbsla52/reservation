package com.media.bus.stop.support

private const val MAX_LOG_VALUE_LENGTH = 50

private val CONTROL_OR_SPACE = Regex("[\\p{C}\\p{Z}]+")

/** 외부에서 온 값을 로그 한 줄에 들어가게 줄바꿈·제어 문자를 공백으로 바꾸고 길면 자른다 */
internal fun toLogLine(value: String): String {
    val line = value.replace(CONTROL_OR_SPACE, " ")

    return if (line.length > MAX_LOG_VALUE_LENGTH) line.take(MAX_LOG_VALUE_LENGTH) + "…" else line
}
