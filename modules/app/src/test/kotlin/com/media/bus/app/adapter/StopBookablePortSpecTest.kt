package com.media.bus.app.adapter

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.support.saveGradeTable
import com.media.bus.app.support.saveManagedStop
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.seedTestRegions
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.stop.BookableStopInfo
import com.media.bus.iam.port.dto.stop.GradeCandidateInfo
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.*

/** reservation과 iam이 포트로 받는 정류장의 부킹 가능 여부·등급·지역을 실제 어댑터와 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("포트로 받는 정류장의 부킹 가능 여부")
class StopBookablePortSpecTest {

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var stopLookupPort: StopLookupPort

    @Autowired
    private lateinit var stopAdminPort: StopAdminPort

    @Autowired
    private lateinit var bookingStopLookupPort: BookingStopLookupPort

    private val token = UUID.randomUUID().toString().take(8)
    private val graded = newTestStop("$token-나 등급 있음")
    private val ungraded = newTestStop("$token-가 등급 없음")
    private val stopped = newTestStop("$token-관리 안 함")
    private val unmanaged = newTestStop("$token-관리 대상 아님").copy(arsNo = null)

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            seedTestRegions()
            clearGradeTables()
        }
    }

    @Test
    fun `reservation이 받는 bookable은 등급 없는 정류장과 관리 안 하는 정류장에서 거짓이고 등급 있는 정류장에서만 참이다`() {
        val ids = saveAll()
        val expected = mapOf(ids[0] to true, ids[1] to false, ids[2] to false, ids[3] to false)

        assertThat(stopLookupPort.findStopsForSale(ids).associate { it.id to it.bookable }).containsExactlyInAnyOrderEntriesOf(expected)
        assertThat(ids.associateWith { stopLookupPort.findStopsForSale(listOf(it)).single().bookable })
            .containsExactlyInAnyOrderEntriesOf(expected)
    }

    @Test
    fun `적용된 등급표가 없으면 reservation이 받는 bookable은 모두 거짓이다`() {
        val id = inTransaction {
            val id = graded.save()
            saveManagedStop(id)
            saveGradeTable(GradeTableStatus.DRAFT, graded to "SSA")
            id
        }

        assertThat(stopLookupPort.findStopsForSale(listOf(id)).map { it.bookable }).containsExactly(false)
    }

    @Test
    fun `reservation이 받는 정류장 번호는 저장된 값이고 없으면 비어 있다`() {
        val ids = saveAll()

        val expected = mapOf(ids[0] to graded.arsNo, ids[1] to ungraded.arsNo, ids[2] to stopped.arsNo, ids[3] to null)
        assertThat(stopLookupPort.findStopsForSale(ids).associate { it.id to it.arsNo }).containsExactlyInAnyOrderEntriesOf(expected)
        assertThat(stopLookupPort.findStopNames(ids).associate { it.id to it.arsNo }).containsExactlyInAnyOrderEntriesOf(expected)
    }

    @Test
    fun `화면용 조회는 번호와 이름을 주고 없는 정류장은 빼며 빈 입력이면 비어 있다`() {
        val id = saveAll().first()

        val names = stopLookupPort.findStopNames(listOf(id, UUID.randomUUID()))

        assertThat(names.map { it.id to it.stopName }).containsExactly(id to graded.name)
        assertThat(stopLookupPort.findStopNames(emptyList())).isEmpty()
        assertThat(stopLookupPort.findStopsForSale(emptyList())).isEmpty()
    }

    @Test
    fun `iam이 받는 등급 정보는 등급 이름과 부킹 가능 여부이고 관리 대상이 아니면 맵에 없다`() {
        val ids = saveAll()

        val infos = bookingStopLookupPort.getManagedStopInfos(ids)

        assertThat(infos).containsOnlyKeys(ids[0], ids[1], ids[2])
        assertThat(infos[ids[0]]).isEqualTo(ManagedStopInfo("SA", true))
        assertThat(infos[ids[1]]).isEqualTo(ManagedStopInfo(null, false))
        assertThat(infos.getValue(ids[2]).bookable).isFalse()
    }

    @Test
    fun `iam이 받는 부킹할 수 있는 정류장 목록에는 등급 있는 정류장만 이름순으로 있다`() {
        val another = newTestStop("$token-가 다른 곳")
        val ids = saveAll(another)

        val page = stopAdminPort.getBookableStopPage(token, 0, 20)
        val second = stopAdminPort.getBookableStopPage(token, 1, 1)

        assertThat(page.items).containsExactly(
            BookableStopInfo(ids[4], another.stopId, another.arsNo, another.name),
            BookableStopInfo(ids[0], graded.stopId, graded.arsNo, graded.name),
        )
        assertThat(listOf(page.totalCnt, page.pageRows, page.pageNum)).containsExactly(2L, 20, 0)
        assertThat(second.items.map { it.stopId }).containsExactly(ids[0])
        assertThat(listOf(second.totalCnt, second.pageRows, second.pageNum)).containsExactly(2L, 1, 1)
    }

    @Test
    fun `iam이 받는 지역 사슬은 아래에서 위로 이어지고 지역이 비었으면 없다`() {
        val (city, unresolved) = inTransaction {
            val ids = listOf(graded, ungraded).map { it.save() }
            saveManagedStop(ids[0], region = "41110")
            saveManagedStop(ids[1])
            ids
        }

        assertThat(stopAdminPort.getRegionChains(listOf(city, unresolved)))
            .containsExactlyInAnyOrderEntriesOf(mapOf(city to listOf("41110", "41")))
    }

    @Test
    fun `iam이 코드로 찾은 등급표 줄은 등록된 정류장이면 PK가 있고 아니면 비어 있다`() {
        val ids = saveAll()
        val unregistered = newTestStop("$token-DB에 없음").copy(arsNo = graded.arsNo)
        inTransaction {
            clearGradeTables()
            saveManagedStop(ids[0])
            saveGradeTable(GradeTableStatus.CURRENT, graded to "SA", unregistered to "B")
        }
        val arsNo = checkNotNull(graded.arsNo)

        val found = context.getBean(StopGradeAdminPort::class.java).findGradeCandidates(listOf(arsNo, "00000"))

        assertThat(found).containsOnlyKeys(arsNo)
        assertThat(found.getValue(arsNo)).containsExactlyInAnyOrder(
            GradeCandidateInfo(graded.stopId, arsNo, graded.name, ids[0]),
            GradeCandidateInfo(unregistered.stopId, arsNo, unregistered.name, null),
        )
    }

    /** 등급 있음, 등급 없음, 관리 안 함, 관리 대상 아님 순서로 저장하고 더 받은 정류장은 B 등급으로 저장한다 */
    private fun saveAll(vararg others: TestStop): List<UUID> = inTransaction {
        val ids = listOf(graded, ungraded, stopped, unmanaged, *others).map { it.save() }
        saveManagedStop(ids[0])
        saveManagedStop(ids[1])
        saveManagedStop(ids[2], ManagedStopStatus.INACTIVE)
        ids.drop(4).forEach { saveManagedStop(it) }
        saveGradeTable(GradeTableStatus.CURRENT, graded to "SA", stopped to "SA", *others.map { it to "B" }.toTypedArray())
        ids
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }
}
