package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.TestStop
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.stop.entity.StopTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.*

/** 관리자 정류장 조회의 식별자 우선순위와 페이지 값을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("관리자 정류장 조회")
class AdminStopSearchApiTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `pk와 stopId와 arsNo와 stopName으로 각각 그 정류장만 찾는다`() {
        val stops = saveStops()

        assertThat(search("pk=${stops.byPk.pk}").stops).containsExactly(stops.byPk)
        assertThat(search("stopId=${stops.byStopId.stop.stopId}").stops).containsExactly(stops.byStopId)
        assertThat(search("arsNo=${stops.arsNo}").stops).containsExactlyInAnyOrderElementsOf(stops.byArsNo)
        assertThat(search("stopName=${stops.namePrefix}").stops).containsExactlyInAnyOrderElementsOf(stops.byName)
    }

    @Test
    fun `식별자를 함께 주면 pk와 stopId와 arsNo와 stopName 순으로 앞의 것만 쓰고 keyword는 쓰지 않는다`() {
        val stops = saveStops()
        val byName = "keyword=${newToken()}&stopName=${stops.namePrefix}"
        val byArsNo = "$byName&arsNo=${stops.arsNo}"
        val byStopId = "$byArsNo&stopId=${stops.byStopId.stop.stopId}"
        val byPk = "$byStopId&pk=${stops.byPk.pk}"

        assertThat(search(byPk).stops).containsExactly(stops.byPk)
        assertThat(search(byStopId).stops).containsExactly(stops.byStopId)
        assertThat(search(byArsNo).stops).containsExactlyInAnyOrderElementsOf(stops.byArsNo)
        assertThat(search(byName).stops).containsExactlyInAnyOrderElementsOf(stops.byName)
    }

    @Test
    fun `식별자로 찾으면 page와 size와 상관없이 모두 한 페이지로 주고 pageNum은 0, pageRows는 요청한 size다`() {
        val stops = saveStops()
        val paging = "page=4&size=1"

        assertThat(search("pk=${stops.byPk.pk}&$paging").paging).isEqualTo(Paging(1, 1, 0, 1))
        assertThat(search("stopId=${stops.byStopId.stop.stopId}&$paging").paging).isEqualTo(Paging(1, 1, 0, 1))
        assertThat(search("arsNo=${stops.arsNo}&$paging").paging).isEqualTo(Paging(2, 2, 0, 1))
        assertThat(search("stopName=${stops.namePrefix}&$paging").paging).isEqualTo(Paging(3, 3, 0, 1))
        assertThat(search("pk=${UUID.randomUUID()}&$paging").paging).isEqualTo(Paging(0, 0, 0, 1))
    }

    @Test
    fun `식별자가 없으면 keyword가 들어 있는 정류장을 이름순으로 page와 size에 맞게 나눈다`() {
        val stops = saveStops()
        val keyword = newToken()
        val saved = saveNamed(5) { "정류장 $keyword-$it" }

        val pages = List(4) { search("keyword=$keyword&page=$it&size=2") }

        assertThat(pages.map { it.stops }).containsExactly(saved.take(2), saved.slice(2..3), saved.drop(4), emptyList())
        assertThat(pages.map { it.paging })
            .containsExactly(Paging(2, 5, 0, 2), Paging(2, 5, 1, 2), Paging(1, 5, 2, 2), Paging(0, 5, 3, 2))
        assertThat(search("keyword=${stops.namePrefix}").paging).isEqualTo(Paging(3, 3, 0, 20))
    }

    @Test
    fun `식별자와 keyword가 모두 없으면 전체 정류장을 page와 size에 맞게 나눈다`() {
        saveStops()
        val total = api.inTransaction { StopTable.selectAll().count() }

        assertThat(search("page=1&size=3").paging).isEqualTo(Paging(3, total, 1, 3))
    }

    /** 찾는 식별자마다 결과가 다른 정류장을 저장한다 */
    private fun saveStops(): SearchStops {
        val arsNo = requireNotNull(newTestStop("번호만 쓴다").arsNo)
        val namePrefix = newToken()

        return SearchStops(
            byPk = saveNamed(1) { newToken() }.single(),
            byStopId = saveNamed(1) { newToken() }.single(),
            arsNo = arsNo,
            byArsNo = saveNamed(2, arsNo) { newToken() },
            namePrefix = namePrefix,
            byName = saveNamed(3) { "$namePrefix-$it" },
        )
    }

    private fun saveNamed(
        count: Int,
        sharedArsNo: String? = null,
        nameOf: (Int) -> String,
    ): List<SavedStop> = api.inTransaction {
        List(count) { index ->
            val generated = newTestStop(nameOf(index))
            val stop = generated.copy(arsNo = sharedArsNo ?: generated.arsNo)
            SavedStop(stop.save(), stop)
        }
    }

    /** 다른 테스트가 남긴 정류장의 이름과 겹치지 않는 값 */
    private fun newToken(): String = "find" + UUID.randomUUID().toString().replace("-", "").take(12)

    private fun search(query: String): SearchReply {
        val response = api.send("GET", "/admin/stop?$query", master.headers)
        api.assertSuccess(response)
        val data = api.data(response)
        val stops = data.path("items").toList().map {
            SavedStop(
                UUID.fromString(it.path("id").asString()),
                TestStop(it.path("stopId").asString(), it.path("arsNo").asString(), it.path("stopName").asString()),
            )
        }

        return SearchReply(
            stops,
            Paging(stops.size, data.path("totalCnt").asLong(), data.path("pageNum").asInt(), data.path("pageRows").asInt()),
        )
    }

    /** 저장한 정류장과 PK */
    private data class SavedStop(
        val pk: UUID,
        val stop: TestStop,
    )

    /** 식별자마다 찾아져야 하는 정류장 */
    private data class SearchStops(
        val byPk: SavedStop,
        val byStopId: SavedStop,
        val arsNo: String,
        val byArsNo: List<SavedStop>,
        val namePrefix: String,
        val byName: List<SavedStop>,
    )

    /** 응답의 정류장과 페이지 값 */
    private data class SearchReply(
        val stops: List<SavedStop>,
        val paging: Paging,
    )

    /** 받은 건수, 전체 건수, 페이지 번호, 페이지 크기 */
    private data class Paging(
        val received: Int,
        val totalCnt: Long,
        val pageNum: Int,
        val pageRows: Int,
    )
}
