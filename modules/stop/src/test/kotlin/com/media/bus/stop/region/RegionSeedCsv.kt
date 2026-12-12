package com.media.bus.stop.region

import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel

/** V008 시드 CSV 한 행 */
data class RegionSeedRow(
    val code: String,
    val name: String,
    val level: RegionLevel,
    val parentCode: String?,
    val active: Boolean,
)

/** changelog 시드 CSV를 읽는다. Liquibase처럼 NULL 문자열은 null로 읽는다 */
object RegionSeedCsv {

    private const val PATH = "/db/changelog/stop/data/V008_region.csv"

    /** 시드 행을 파일 순서대로 돌려준다 */
    fun rows(): List<RegionSeedRow> = checkNotNull(javaClass.getResource(PATH)).readText(Charsets.UTF_8).lines()
        .drop(1)
        .filter { it.isNotBlank() }
        .map { line ->
            val cells = line.split(",")
            RegionSeedRow(cells[0], cells[1], RegionLevel.valueOf(cells[2]), cells[3].takeUnless { it == "NULL" }, cells[4].toBoolean())
        }

    /** 테스트 DB에 시드를 넣는다. 트랜잭션 안에서 부른다 */
    fun insertAll() = rows().forEach { RegionEntity.create(it.code, it.name, it.level, it.parentCode, it.active) }
}
