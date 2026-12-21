package com.media.bus.stop.grade

import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.BookableStopView
import com.media.bus.stop.grade.dto.GradeCandidate
import com.media.bus.stop.grade.dto.ManagedStopInfo
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.*

/** 관리 대상 정류장의 등급·부킹 가능 여부·지역과 등급표에서 코드로 찾기를 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("관리 대상 정류장 조회")
class ManagedStopQuerySpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Nested
    @DisplayName("등급과 부킹 가능 여부")
    inner class Bookable {

        @Test
        fun `관리 중이고 현재 등급표에 등급이 있어야 부킹할 수 있고 관리 대상이 아니면 맵에 없다`() {
            val graded = db.saveStop(standardId(1), arsNo(1), "등급 있음")
            val stopped = db.saveStop(standardId(2), arsNo(2), "관리 안 함")
            val unmanaged = db.saveStop(standardId(3), arsNo(3), "관리 대상 아님")
            val ungraded = db.saveStop(standardId(4), arsNo(4), "등급 없음")
            db.activatedTable(gradeRow(1, grade = "SA"), gradeRow(2, grade = "B"))
            db.changeManagedStatus(stopped, ManagedStopStatus.INACTIVE)
            db.saveManagedStop(ungraded)

            val infos = infos(graded, stopped, unmanaged, ungraded)

            assertThat(infos).containsOnlyKeys(graded, stopped, ungraded)
            assertThat(infos[graded]).isEqualTo(ManagedStopInfo(SalesGrade.SA, true))
            assertThat(infos[ungraded]).isEqualTo(ManagedStopInfo(null, false))
            assertThat(infos.getValue(stopped).bookable).isFalse()
            assertThat(bookableNames()).containsExactly("등급 있음")
        }

        @Test
        fun `적용된 등급표가 없으면 준비 중인 등급표에 있어도 부킹할 수 있는 정류장이 없다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))
            db.saveManagedStop(stop)
            db.draftTable(listOf(gradeRow(1, grade = "SSA")))

            assertThat(infos(stop)).containsExactlyInAnyOrderEntriesOf(mapOf(stop to ManagedStopInfo(null, false)))
            val page = db.tx { db.queryService.findBookablePage(null, 0, 20) }
            assertThat(page.items to page.totalCnt).isEqualTo(emptyList<BookableStopView>() to 0L)
        }

        @Test
        fun `새 등급표에서 빠진 정류장은 관리 대상에 남지만 등급이 없어 부킹할 수 없다`() {
            val kept = db.saveStop(standardId(1), arsNo(1), "남은 곳")
            val dropped = db.saveStop(standardId(2), arsNo(2), "빠진 곳")
            db.activatedTable(gradeRow(1), gradeRow(2))

            db.activatedTable(gradeRow(1))

            assertThat(db.managedStatuses())
                .containsExactlyInAnyOrderEntriesOf(mapOf(kept to ManagedStopStatus.ACTIVE, dropped to ManagedStopStatus.ACTIVE))
            assertThat(infos(kept, dropped)).containsExactlyInAnyOrderEntriesOf(
                mapOf(kept to ManagedStopInfo(SalesGrade.A, true), dropped to ManagedStopInfo(null, false)),
            )
            assertThat(bookableNames()).containsExactly("남은 곳")
        }

        @Test
        fun `새 등급표에 정류장 ID는 있지만 코드가 다르면 같은 정류장이 아니므로 등급이 없다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))
            db.activatedTable(gradeRow(1))

            db.activatedTable(gradeRow(1, arsNo = arsNo(2)))

            assertThat(infos(stop)).containsExactlyInAnyOrderEntriesOf(mapOf(stop to ManagedStopInfo(null, false)))
            assertThat(bookableNames()).isEmpty()
        }

        @Test
        fun `등급은 지난 등급표가 아니라 현재 등급표의 값이다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))
            db.activatedTable(gradeRow(1, grade = "SSA"))
            db.activatedTable(gradeRow(1, grade = "B"))

            assertThat(infos(stop).getValue(stop).grade).isEqualTo(SalesGrade.B)
            assertThat(managedNames(grade = SalesGrade.SSA)).isEmpty()
            assertThat(managedNames(grade = SalesGrade.B)).hasSize(1)
        }

        @Test
        fun `빈 목록을 물으면 빈 맵이다`() {
            assertThat(infos()).isEmpty()
        }
    }

    @Nested
    @DisplayName("부킹할 수 있는 정류장 목록")
    inner class BookablePage {

        @Test
        fun `이름순으로 나눠 주고 전체 수에는 부킹할 수 없는 정류장을 넣지 않는다`() {
            val ids = listOf("다 정류장", "가 정류장", "나 정류장").mapIndexed { index, name -> db.saveStop(standardId(index + 1), arsNo(index + 1), name) }
            db.saveStop(standardId(9), arsNo(9), "가가 관리 대상 아님")
            db.activatedTable(gradeRow(1), gradeRow(2), gradeRow(3))

            val first = db.tx { db.queryService.findBookablePage(null, 0, 2) }
            val second = db.tx { db.queryService.findBookablePage(null, 1, 2) }

            assertThat(first.items).containsExactly(
                BookableStopView(ids[1], standardId(2), arsNo(2), "가 정류장"),
                BookableStopView(ids[2], standardId(3), arsNo(3), "나 정류장"),
            )
            assertThat(second.items.map { it.stopName }).containsExactly("다 정류장")
            assertThat(
                listOf(first, second).map {
                    Triple(it.totalCnt, it.pageRows, it.pageNum)
                },
            ).containsExactly(Triple(3L, 2, 0), Triple(3L, 2, 1))
        }

        @Test
        fun `검색어는 이름과 정류장 번호로 찾는다`() {
            db.saveStop(standardId(1), arsNo(1), "파랑 정류장 1")
            db.saveStop(standardId(2), arsNo(2), "빨강 정류장")
            db.activatedTable(gradeRow(1), gradeRow(2))

            assertThat(bookableNames("파랑")).containsExactly("파랑 정류장 1")
            assertThat(bookableNames(arsNo(2))).containsExactly("빨강 정류장")
            assertThat(bookableNames("없는이름")).isEmpty()
        }
    }

    @Nested
    @DisplayName("관리 대상 정류장 목록")
    inner class ManagedPage {

        @Test
        fun `등급과 검색어로 거르고 등급이 없는 정류장은 등급을 비워 준다`() {
            val ssa = db.saveStop(standardId(1), arsNo(1), "파랑 정류장 1")
            db.saveStop(standardId(2), arsNo(2), "파랑 정류장 2")
            db.saveStop(standardId(3), arsNo(3), "빨강 정류장")
            val ungraded = db.saveStop(standardId(4), arsNo(4), "파랑 등급 없음")
            db.saveStop(standardId(5), arsNo(5), "파랑 관리 대상 아님")
            db.activatedTable(gradeRow(1, grade = "SSA"), gradeRow(2, grade = "B"), gradeRow(3, grade = "SSA"))
            db.saveManagedStop(ungraded)

            assertThat(managedNames()).containsExactlyInAnyOrder("파랑 정류장 1", "파랑 정류장 2", "빨강 정류장", "파랑 등급 없음")
            assertThat(managedNames(grade = SalesGrade.SSA)).containsExactlyInAnyOrder("파랑 정류장 1", "빨강 정류장")
            assertThat(managedNames(keyword = "파랑")).containsExactlyInAnyOrder("파랑 정류장 1", "파랑 정류장 2", "파랑 등급 없음")
            assertThat(managedNames(keyword = arsNo(3))).containsExactly("빨강 정류장")

            val both = db.tx { db.queryService.findPage("파랑", SalesGrade.SSA, 0, 20) }
            assertThat(both.totalCnt).isEqualTo(1)
            val found = both.items.single()
            assertThat(listOf(found.stopId, found.standardStopId, found.arsNo, found.stopName, found.grade, found.status, found.regionName))
                .containsExactly(ssa, standardId(1), arsNo(1), "파랑 정류장 1", SalesGrade.SSA, ManagedStopStatus.ACTIVE, null)
            val ungradedView = db.tx { db.queryService.findPage("파랑 등급 없음", null, 0, 20) }.items.single()
            assertThat(ungradedView.stopId to ungradedView.grade).isEqualTo(ungraded to null)
        }

        @Test
        fun `나눠서 줘도 모든 정류장이 한 번씩 나오고 전체 수가 같다`() {
            (1..3).forEach { db.saveStop(standardId(it), arsNo(it), "정류장 $it") }
            db.activatedTable(gradeRow(1), gradeRow(2), gradeRow(3))

            val pages = (0..1).map { page -> db.tx { db.queryService.findPage(null, null, page, 2) } }

            assertThat(pages.map { it.items.size to it.totalCnt }).containsExactly(2 to 3L, 1 to 3L)
            assertThat(pages.flatMap { it.items }.map { it.stopName }).containsExactlyInAnyOrder("정류장 1", "정류장 2", "정류장 3")
        }

        @Test
        fun `지역이 정해진 정류장은 지역 이름을 준다`() {
            saveRegions()
            val stop = db.saveStop(standardId(1), arsNo(1))
            db.activatedTable(gradeRow(1))
            setRegion(stop, "41110")

            assertThat(db.tx { db.queryService.findPage(null, null, 0, 20) }.items.single().regionName).contains("수원시")
        }
    }

    @Nested
    @DisplayName("지역 사슬")
    inner class RegionChain {

        @Test
        fun `지역에서 상위로 올라간 코드를 아래에서 위로 주고 지역이 비었거나 관리 대상이 아니면 결과에 없다`() {
            saveRegions()
            val city = managedStopIn(1, "41110")
            val district = managedStopIn(2, "11110")
            val province = managedStopIn(3, "41")
            val unresolved = managedStopIn(4, null)
            val unmanaged = db.saveStop(standardId(5), arsNo(5))

            val chains = db.tx { db.queryService.findRegionChains(listOf(city, district, province, unresolved, unmanaged)) }

            assertThat(chains).containsExactlyInAnyOrderEntriesOf(
                mapOf(city to listOf("41110", "41"), district to listOf("11110", "11"), province to listOf("41")),
            )
        }

        @Test
        fun `일반구는 시와 도까지 세 단계를 올라간다`() {
            saveRegions()
            val stop = managedStopIn(1, "41111")

            val chains = db.tx { db.queryService.findRegionChains(listOf(stop)) }

            assertThat(chains).containsExactlyInAnyOrderEntriesOf(mapOf(stop to listOf("41111", "41110", "41")))
        }

        private fun managedStopIn(number: Int, regionCode: String?): UUID {
            val stop = db.saveStop(standardId(number), arsNo(number))
            db.saveManagedStop(stop)
            setRegion(stop, regionCode)

            return stop
        }
    }

    @Nested
    @DisplayName("등급표에서 코드로 찾기")
    inner class GradeCandidates {

        @Test
        fun `현재 등급표의 모든 줄에서 찾고 등록된 정류장이면 PK를 함께 준다`() {
            val registered = db.saveStop(standardId(1), arsNo(1), "DB 이름")
            db.saveStop(standardId(3), arsNo(30))
            db.activatedTable(gradeRow(1, name = "등록된 곳"), gradeRow(2, name = "DB에 없는 곳"), gradeRow(3, name = "코드가 다른 곳"))

            val found = candidates(arsNo(1), arsNo(2), arsNo(3), arsNo(4))

            assertThat(found).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    arsNo(1) to listOf(GradeCandidate(standardId(1), arsNo(1), "등록된 곳", registered)),
                    arsNo(2) to listOf(GradeCandidate(standardId(2), arsNo(2), "DB에 없는 곳", null)),
                    arsNo(3) to listOf(GradeCandidate(standardId(3), arsNo(3), "코드가 다른 곳", null)),
                ),
            )
        }

        @Test
        fun `같은 코드를 쓰는 줄이 둘이면 하나가 등록되지 않았어도 둘 다 준다`() {
            val registered = db.saveStop(standardId(1), arsNo(1))
            db.activatedTable(gradeRow(1), gradeRow(2, arsNo = arsNo(1)))

            assertThat(candidates(arsNo(1)).getValue(arsNo(1)).map { it.standardStopId to it.stopId })
                .containsExactlyInAnyOrder(standardId(1) to registered, standardId(2) to null)
        }

        @Test
        fun `4자리로 올린 줄은 0을 채운 5자리 코드로 찾는다`() {
            db.activatedTable(gradeRow(1, arsNo = "9001"))

            assertThat(candidates("09001").getValue("09001").map { it.arsNo to it.standardStopId }).containsExactly("09001" to standardId(1))
        }

        @Test
        fun `적용 중이 아닌 등급표의 줄은 찾지 않는다`() {
            db.activatedTable(gradeRow(1))
            db.activatedTable(gradeRow(2))
            db.draftTable(listOf(gradeRow(3)))

            assertThat(candidates(arsNo(1), arsNo(2), arsNo(3))).containsOnlyKeys(arsNo(2))
        }

        private fun candidates(vararg arsNos: String): Map<String, List<GradeCandidate>> =
            db.tx { db.queryService.findGradeCandidates(arsNos.toList()) }
    }

    private fun infos(vararg stops: UUID): Map<UUID, ManagedStopInfo> = db.tx { db.queryService.findInfoByIds(stops.toList()) }

    private fun bookableNames(keyword: String? = null): List<String> =
        db.tx { db.queryService.findBookablePage(keyword, 0, 100) }.items.map { it.stopName }

    private fun managedNames(keyword: String? = null, grade: SalesGrade? = null): List<String> =
        db.tx { db.queryService.findPage(keyword, grade, 0, 100) }.items.map { it.stopName }

    private fun saveRegions() = db.tx {
        RegionEntity.create("11", "서울특별시", RegionLevel.SIDO, null, true)
        RegionEntity.create("41", "경기도", RegionLevel.SIDO, null, true)
        RegionEntity.create("11110", "종로구", RegionLevel.SIGUNGU, "11", true)
        RegionEntity.create("41110", "수원시", RegionLevel.SIGUNGU, "41", true)
        RegionEntity.create("41111", "장안구", RegionLevel.SIGUNGU, "41110", true)
    }

    private fun setRegion(stopPk: UUID, regionCode: String?) = db.tx {
        ManagedStopTable.update({ ManagedStopTable.stopId eq stopPk }) { it[ManagedStopTable.regionCode] = regionCode }
    }
}
