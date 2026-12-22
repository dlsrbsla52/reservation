package com.media.bus.stop.support

/** 파일로 올린 정류장 이름의 정리 규칙. 노선정류소와 등급표가 같이 쓴다 */
object StopName {

    private val LINE_BREAKS = Regex("[\r\n]")

    /** 줄바꿈(CR·LF)을 모두 없애고 앞뒤 공백(전각 공백·NBSP 포함)을 뺀다. 가운데 공백은 그대로 둔다 */
    fun normalize(value: String): String = value.replace(LINE_BREAKS, "").trim()
}
