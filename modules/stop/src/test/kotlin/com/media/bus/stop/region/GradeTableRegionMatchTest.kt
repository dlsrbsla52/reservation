package com.media.bus.stop.region

import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.entity.RegionTable
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import java.util.*

/** 등급표 원본(저장소 밖 등급표_RAW.tsv)의 서울 자치구 이름이 지역 시드와 1:1로 맞는지 확인한다(GRADE_TABLE_RAW_TSV가 있을 때만) */
@EnabledIfEnvironmentVariable(named = "GRADE_TABLE_RAW_TSV", matches = ".+")
class GradeTableRegionMatchTest {

    private val database = Database.connect(
        "jdbc:h2:mem:region_grade_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )
    private val service = RegionService(RegionRepository())

    @Test
    fun `등급표의 서울 자치구 이름 25개가 모두 서울 시군구 코드로 바뀌고 시드의 서울 시군구와 1대1이다`() {
        val names = File(System.getenv("GRADE_TABLE_RAW_TSV")).readLines(Charsets.UTF_8)
            .flatMap { line -> line.split('\t').filter { it.startsWith("N=") }.map { it.removePrefix("N=").trim() } }
            .filterNot { it == "지역명" || it.isEmpty() }
            .toSet()

        val resolved = transaction(database) {
            exec("CREATE SCHEMA IF NOT EXISTS stop")
            SchemaUtils.create(RegionTable)
            RegionSeedCsv.insertAll()
            names.associateWith { service.resolve("서울특별시", it)?.code }
        }

        val seoul = RegionSeedCsv.rows().filter { it.level == RegionLevel.SIGUNGU && it.parentCode == "11" }.map { it.code }
        assertThat(names).hasSize(25)
        assertThat(resolved.filterValues { it == null }.keys).describedAs("시드에 없는 등급표 지역명").isEmpty()
        assertThat(resolved.values.toSet()).containsExactlyInAnyOrderElementsOf(seoul)
    }
}
