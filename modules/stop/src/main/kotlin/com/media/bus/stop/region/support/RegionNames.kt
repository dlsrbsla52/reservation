package com.media.bus.stop.region.support

/** 지역 이름 표기를 기준 테이블의 이름으로 맞추는 규칙. 이름을 코드로 바꿀 때는 이 규칙만 쓴다 */
object RegionNames {

    private val WHITESPACE = Regex("\\s+")

    private val SIDO_ALIASES: Map<String, String> = mapOf(
        "서울특별시" to listOf("서울", "서울시"),
        "부산광역시" to listOf("부산", "부산시"),
        "대구광역시" to listOf("대구", "대구시"),
        "인천광역시" to listOf("인천", "인천시"),
        "대전광역시" to listOf("대전", "대전시"),
        "울산광역시" to listOf("울산", "울산시"),
        "세종특별자치시" to listOf("세종", "세종시"),
        "경기도" to listOf("경기"),
        "충청북도" to listOf("충북"),
        "충청남도" to listOf("충남"),
        "경상북도" to listOf("경북"),
        "경상남도" to listOf("경남"),
        "강원특별자치도" to listOf("강원", "강원도"),
        "전북특별자치도" to listOf("전북", "전라북도"),
        "제주특별자치도" to listOf("제주", "제주도"),
        "전남광주통합특별시" to listOf("전남", "전라남도", "광주광역시"),
    ).flatMap { (official, aliases) -> aliases.map { it to official } }.toMap()

    /** 시도 이름을 기준 이름으로 바꾼다. 공백을 빼고, 줄임말·예전 이름이면 지금 이름으로 바꾼다 */
    fun sido(name: String): String = compact(name).let { SIDO_ALIASES[it] ?: it }

    /** 시군구 이름을 기준 이름으로 바꾼다. 공백만 뺀다 */
    fun sigungu(name: String): String = compact(name)

    private fun compact(name: String): String = name.replace(WHITESPACE, "")
}
