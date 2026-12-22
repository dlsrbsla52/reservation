package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.SqlRecordingDataSource
import com.media.bus.app.support.SqlRecordingPostProcessor
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import javax.sql.DataSource

/** 부킹 관리 목록이 정류장·회원·회사·구역을 한 쪽에 한 번씩 묶어 조회하는지 실제 요청이 준비한 SQL로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, SqlRecordingPostProcessor::class)
@DisplayName("부킹 관리 목록의 조회 횟수")
class AdminPartnerBookingQueryCountSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    private lateinit var dataSource: DataSource

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }

    @Test
    fun `목록 20건을 조회해도 정류장과 회원과 회사와 구역의 조회가 2건일 때보다 늘지 않는다`() {
        val recorder = dataSource as SqlRecordingDataSource
        fx.prepare()
        val master = api.admin()
        val agencies = List(4) { fx.agency() }
        fx.zone("PARTNER", agencies[0].id, HOME_REGION)
        val requesters = List(10) { api.saveMember(MemberType.PARTNER).id }
        fun bookAt(index: Int) = fx.book(agencies[index % agencies.size].id, requesters[index % requesters.size], fx.stop(grade = "A"))
        val query = "?keyword=${fx.token}&size=20"
        (0 until 2).forEach { bookAt(it) }

        lateinit var few: HttpResponse<String>
        val fewStatements = recorder.record { few = fx.list(master.headers, query) }
        (2 until 20).forEach { bookAt(it) }
        lateinit var many: HttpResponse<String>
        val manyStatements = recorder.record { many = fx.list(master.headers, query) }

        assertThat(fx.items(few).size to fx.items(many).size).isEqualTo(2 to 20)
        assertThat(countOf(fewStatements, RESERVATION) to countOf(manyStatements, RESERVATION)).matches { it.first > 0 && it.second > 0 }
        LOOKUPS.forEach { (name, table) ->
            assertThat(countOf(manyStatements, table)).describedAs(name).isLessThanOrEqualTo(countOf(fewStatements, table))
        }
    }

    private fun countOf(statements: List<String>, table: Regex): Int =
        statements.count { table.containsMatchIn(it.lowercase().replace("\"", "")) }

    companion object {

        private val RESERVATION = Regex("""\breservation\.reservation\b""")

        private val LOOKUPS = mapOf(
            "정류장" to Regex("""\bstop\.\w+"""),
            "회원" to Regex("""\bauth\.member\b"""),
            "회사" to Regex("""\bauth\.sales_agency\b"""),
            "구역" to Regex("""\bauth\.sales_zone\w*"""),
        )
    }
}
