package com.media.bus.iam.sales.zone.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.salesCalendarOn
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertDistrict
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.salesZoneService
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.util.*

/** 지역 빼기 감사 기록의 removed와 regionCode가 오늘 화면 값이 아니라 실제로 처리한 배정을 따르는지 실제 DB(H2)로 확인한다. 날짜는 오늘(한국)에서 센 날 수다 */
@DisplayName("판매 구역 지역 빼기 감사 기록")
class AdminSalesZoneFacadeSpecTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesZoneTable, SalesZoneDistrictTable) } }
    private val today: LocalDate = LocalDate.now(SalesCalendar.ZONE)
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminSalesZoneFacade(salesZoneService(), AuditLogService(auditLogWriter), salesCalendarOn(today))
    private val adminId = UUID.randomUUID()
    private val written = mutableListOf<WrittenAudit>()

    init {
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += WrittenAudit(thirdArg(), arg(4), arg<String?>(8).orEmpty())
        }
    }

    @ParameterizedTest(name = "시작 {0}일·끝 {1}일인 배정을 {2}일로 끝내면 removed={3}")
    @CsvSource(
        nullValues = ["-"],
        value = [
            "-10, -, -3, false",
            "-20, -10, 10, false",
            "-20, -10, -5, false",
            "-20, -10, -21, true",
            "-10, -, -11, true",
            "-10, -, -10, false",
            "-10, -, 5, false",
            "10, -, 5, true",
            "10, -, 9, true",
            "10, -, 10, false",
            "10, -, 20, false",
        ],
    )
    fun `지역 빼기 감사 기록의 removed는 배정을 실제로 지웠는지이고 regionCode는 처리한 배정의 지역이다`(
        fromDays: Long,
        toDays: Long?,
        endDays: Long,
        removed: Boolean,
    ) {
        val zoneId = database.tx { insertZone(ZoneType.STAFF) }
        val districtId = database.tx { insertDistrict(zoneId, REGION_CODE, today.plusDays(fromDays), toDays?.let(today::plusDays)) }

        database.tx { facade.endDistrict(adminId, zoneId, districtId, today.plusDays(endDays)) }

        val audit = written.single()
        val detail = JsonMapper.shared().readValue(audit.detail, Map::class.java)
        assertThat(audit.action to audit.targetId).isEqualTo(AuditAction.SALES_ZONE_DISTRICT_END to zoneId.toString())
        assertThat(detail["districtId"]).isEqualTo(districtId.toString())
        assertThat(detail["regionCode"]).isEqualTo(REGION_CODE)
        assertThat(detail["removed"]).isEqualTo(removed)
        assertThat(districtExists(districtId)).isEqualTo(!removed)
    }

    private fun districtExists(districtId: UUID): Boolean = database.tx {
        SalesZoneDistrictTable.selectAll().where { SalesZoneDistrictTable.id eq districtId }.any()
    }

    private data class WrittenAudit(
        val action: String,
        val targetId: String?,
        val detail: String,
    )

    private companion object {

        const val REGION_CODE = "41110"
    }
}
