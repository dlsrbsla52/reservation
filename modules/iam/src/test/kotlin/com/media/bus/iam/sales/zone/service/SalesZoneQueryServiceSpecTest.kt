package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertDistrict
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.*

/** 저장된 배정을 기준일로 골라 정류장마다 판정하는지 확인한다 */
@DisplayName("기준일 구역 판정")
class SalesZoneQueryServiceSpecTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesZoneTable, SalesZoneDistrictTable) } }
    private val service = SalesZoneQueryService(SalesZoneRepository())
    private val start = LocalDate.of(2030, 3, 15)
    private val agencyId = database.saveAgency(UUID.randomUUID())
    private val otherAgencyId = database.saveAgency(UUID.randomUUID())

    @Test
    fun `새 배정 시작일 전날은 이전 배정으로 당일은 새 배정으로 판정한다`() {
        database.tx {
            insertDistrict(insertZone(ZoneType.PARTNER, agencyId), "41110", start.minusDays(30), start.minusDays(1))
            insertDistrict(insertZone(ZoneType.PARTNER, otherAgencyId), "41110", start)
        }

        assertThat(judgeOne(agencyId, start.minusDays(1)) to judgeOne(otherAgencyId, start.minusDays(1)))
            .isEqualTo(ZoneJudgement.ALLOWED to ZoneJudgement.OTHER_ZONE)
        assertThat(judgeOne(agencyId, start) to judgeOne(otherAgencyId, start))
            .isEqualTo(ZoneJudgement.OTHER_ZONE to ZoneJudgement.ALLOWED)
    }

    @Test
    fun `배정은 시작일 당일부터 종료일 당일까지 적용된다`() {
        val end = start.plusDays(10)
        database.tx { insertDistrict(insertZone(ZoneType.PARTNER, agencyId), "41110", start, end) }

        val judgements = listOf(start.minusDays(1), start, start.plusDays(1), end.minusDays(1), end, end.plusDays(1)).map {
            judgeOne(agencyId, it)
        }

        assertThat(judgements).containsExactly(
            ZoneJudgement.NO_ZONE,
            ZoneJudgement.ALLOWED,
            ZoneJudgement.ALLOWED,
            ZoneJudgement.ALLOWED,
            ZoneJudgement.ALLOWED,
            ZoneJudgement.NO_ZONE,
        )
    }

    @Test
    fun `시작일과 종료일이 같은 배정은 그날 하루만 적용된다`() {
        database.tx { insertDistrict(insertZone(ZoneType.PARTNER, agencyId), "41110", start, start) }

        assertThat(listOf(start.minusDays(1), start, start.plusDays(1)).map { judgeOne(agencyId, it) })
            .containsExactly(ZoneJudgement.NO_ZONE, ZoneJudgement.ALLOWED, ZoneJudgement.NO_ZONE)
    }

    @Test
    fun `종료일이 없는 배정은 계속 적용된다`() {
        database.tx { insertDistrict(insertZone(ZoneType.COMMON), "41110", start) }

        assertThat(listOf(start.minusDays(1), start, start.plusYears(30)).map { judgeOne(agencyId, it) })
            .containsExactly(ZoneJudgement.NO_ZONE, ZoneJudgement.ALLOWED, ZoneJudgement.ALLOWED)
    }

    @Test
    fun `요청한 정류장마다 판정하고 지역을 모르는 정류장도 지역 확인 전으로 결과에 넣는다`() {
        val stops = List(8) { UUID.randomUUID() }
        database.tx {
            insertDistrict(insertZone(ZoneType.PARTNER, agencyId), "41110", start)
            insertDistrict(insertZone(ZoneType.PARTNER, otherAgencyId), "41130", start)
            insertDistrict(insertZone(ZoneType.STAFF), "11110", start)
            insertDistrict(insertZone(ZoneType.COMMON), "26", start)
        }
        val chains = mapOf(
            stops[0] to listOf("41110", "41"),
            stops[1] to listOf("41111", "41110", "41"),
            stops[2] to listOf("41130", "41"),
            stops[3] to listOf("11110", "11"),
            stops[4] to listOf("26110", "26"),
            stops[5] to listOf("11140", "11"),
            stops[6] to emptyList(),
        )

        val judgements = database.tx { service.judge(agencyId, chains, stops, start) }

        assertThat(judgements).isEqualTo(
            mapOf(
                stops[0] to ZoneJudgement.ALLOWED,
                stops[1] to ZoneJudgement.ALLOWED,
                stops[2] to ZoneJudgement.OTHER_ZONE,
                stops[3] to ZoneJudgement.OTHER_ZONE,
                stops[4] to ZoneJudgement.ALLOWED,
                stops[5] to ZoneJudgement.NO_ZONE,
                stops[6] to ZoneJudgement.UNKNOWN_REGION,
                stops[7] to ZoneJudgement.UNKNOWN_REGION,
            ),
        )
    }

    @Test
    fun `구역이 하나도 없어도 지역을 모르는 정류장은 구역 없음이 아니라 지역 확인 전이다`() {
        val (known, unknown) = List(2) { UUID.randomUUID() }

        val judgements = database.tx { service.judge(agencyId, mapOf(known to listOf("41110", "41")), listOf(known, unknown), start) }

        assertThat(judgements).isEqualTo(mapOf(known to ZoneJudgement.NO_ZONE, unknown to ZoneJudgement.UNKNOWN_REGION))
    }

    @Test
    fun `대상마다 회사가 달라도 각자의 회사로 판정한다`() {
        val chain = listOf("41111", "41110", "41")
        val (ours, others, noZone, noRegion, emptyRegion) = List(5) { UUID.randomUUID() }
        database.tx { insertDistrict(insertZone(ZoneType.PARTNER, agencyId), "41110", start, start.plusDays(10)) }
        val targets = mapOf(
            ours to ZoneTarget(agencyId, chain),
            others to ZoneTarget(otherAgencyId, chain),
            noZone to ZoneTarget(agencyId, listOf("11110", "11")),
            noRegion to ZoneTarget(agencyId, null),
            emptyRegion to ZoneTarget(agencyId, emptyList()),
        )

        val onEnd = database.tx { service.judgeAll(targets, start.plusDays(10)) }
        val afterEnd = database.tx { service.judgeAll(targets, start.plusDays(11)) }

        assertThat(onEnd).isEqualTo(
            mapOf(
                ours to ZoneJudgement.ALLOWED,
                others to ZoneJudgement.OTHER_ZONE,
                noZone to ZoneJudgement.NO_ZONE,
                noRegion to ZoneJudgement.UNKNOWN_REGION,
                emptyRegion to ZoneJudgement.UNKNOWN_REGION,
            ),
        )
        assertThat(afterEnd[ours] to afterEnd[others]).isEqualTo(ZoneJudgement.NO_ZONE to ZoneJudgement.NO_ZONE)
    }

    private fun judgeOne(agencyId: UUID, date: LocalDate): ZoneJudgement? {
        val stopId = UUID.randomUUID()

        return database.tx { service.judge(agencyId, mapOf(stopId to listOf("41110", "41")), listOf(stopId), date) }[stopId]
    }
}
