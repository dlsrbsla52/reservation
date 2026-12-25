package com.media.bus.app.security

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.app.web.seedTestRegions
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.content.dto.FaqCommand
import com.media.bus.content.dto.InquiryCreateRequest
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.entity.FaqEntity
import com.media.bus.content.entity.FaqTable
import com.media.bus.content.entity.InquiryEntity
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioEntity
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.entity.enums.FaqCategory
import com.media.bus.content.entity.enums.InquiryStatus
import com.media.bus.content.entity.enums.PortfolioCategory
import com.media.bus.content.service.ContentImageService
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.reservation.contract.service.InternalContractFacade
import com.media.bus.stop.dto.response.StopBulkRegisterResult
import com.media.bus.stop.entity.StopPriceEntity
import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.service.StopRegisterService
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 정류장·등급표·문의·콘텐츠를 바꾼 관리자 요청이 감사 로그에 남는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(AdminChangeAuditSpecTest.ProviderMockConfig::class)
@DisplayName("값을 바꾸는 관리자 API의 감사 로그")
class AdminChangeAuditSpecTest {

    /** 공공 API, 이미지 저장소, 계약 조회 실패처럼 테스트에서 만들 수 없는 제공 모듈 서비스만 목으로 바꾸는 설정 */
    @TestConfiguration
    class ProviderMockConfig {

        @Bean
        @Primary
        fun mockStopRegisterService(): StopRegisterService = mockk()

        @Bean
        @Primary
        fun mockContentImageService(): ContentImageService = mockk()

        @Bean
        @Primary
        fun mockInternalContractFacade(): InternalContractFacade = mockk()
    }

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var stopRegisterService: StopRegisterService

    @Autowired
    private lateinit var contentImageService: ContentImageService

    @Autowired
    private lateinit var contractFacade: InternalContractFacade

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val adminId = UUID.randomUUID()
    private val token = "tk${UUID.randomUUID().toString().take(8)}"
    private val session by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(adminId, MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }

    @BeforeEach
    fun setUp() {
        justRun { contentImageService.verifyUploaded(any(), any()) }
        inTransaction {
            createAdminTestTables()
            seedTestRegions()
            SchemaUtils.create(StopPriceHistoryTable, NoticeTable, NoticeImageTable, FaqTable, PortfolioTable)
            FaqTable.deleteAll()
            PortfolioTable.deleteAll()
        }
    }

    @Test
    fun `정류장 단가를 등록하면 정류장을 대상으로 새 단가를 남긴다`() {
        val stopId = saveStop()

        data(call("POST", "/stop/price", mapOf("stopId" to stopId, "unitPrice" to 1_230_000)))

        val row = onlyRow("STOP_PRICE_CREATE", "STOP")
        assertThat(row.targetId).isEqualTo(stopId.toString())
        assertThat(row.detail.amounts()).contains("1230000")
    }

    @Test
    fun `정류장 단가를 수정하면 정류장을 대상으로 이전 단가와 새 단가를 남긴다`() {
        val stopId = saveStop(price = 1_230_000)

        data(call("PUT", "/stop/$stopId/price", mapOf("unitPrice" to 1_450_000)))

        val row = onlyRow("STOP_PRICE_CHANGE", "STOP")
        assertThat(row.targetId).isEqualTo(stopId.toString())
        assertThat(row.detail.path("before").amounts()).contains("1230000").doesNotContain("1450000")
        assertThat(row.detail.path("after").amounts()).contains("1450000").doesNotContain("1230000")
    }

    @Test
    fun `정류장 단가를 삭제하면 정류장을 대상으로 이전 단가를 남긴다`() {
        val stopId = saveStop(price = 1_230_000)

        data(call("DELETE", "/stop/$stopId/price"))

        val row = onlyRow("STOP_PRICE_DELETE", "STOP")
        assertThat(row.targetId).isEqualTo(stopId.toString())
        assertThat(row.detail.amounts()).contains("1230000")
    }

    @Test
    fun `정류장을 단건 등록하면 요청한 관리자로 한 줄 남긴다`() {
        val stop = newTestStop("$token-정류장")

        data(call("POST", "/stop/simple", simpleStopBody(stop)))

        val row = onlyRow("STOP_CREATE", "STOP")
        assertThat(row.detail.text("standardStopId")).isEqualTo(stop.stopId)
    }

    @Test
    fun `정류장을 일괄 등록하면 요청한 관리자로 결과 건수만 남기고 대상 ID는 비운다`() {
        every { stopRegisterService.registerAllFromPublicApi() } returns StopBulkRegisterResult(11, 22, 33, 44, 110)

        data(call("POST", "/stop/register/bulk"))

        val row = onlyRow("STOP_BULK_REGISTER", "STOP")
        assertThat(row.targetId).isNull()
        assertThat(row.detail.leafTexts()).containsExactlyInAnyOrder("11", "22", "33", "44", "110")
    }

    @Test
    fun `등급표에 줄을 올리면 등급표를 대상으로 건수만 남기고 정류장과 등급은 남기지 않는다`() {
        val table = createGradeTable()
        val stops = (1..3).map { newTestStop("$token-정류장 $it") }

        data(call("POST", "/stop/grade-tables/$table/stops", mapOf("rows" to stops.mapIndexed { index, stop -> gradeRow(index + 1, stop) })))

        val row = myRows().single { it.action != "STOP_GRADE_TABLE_CREATE" }
        assertThat(row.action to row.targetType).isEqualTo("STOP_GRADE_ROWS_APPEND" to "STOP_GRADE_TABLE")
        assertThat(row.targetId).isEqualTo(table)
        assertThat(row.detail.leafTexts()).isNotEmpty().containsOnly("3")
        assertThat(row.detail.toString()).doesNotContain(token, "SSA").doesNotContain(stops.map { it.stopId })
    }

    @Test
    fun `문의 상태를 바꾸면 이전 상태와 새 상태를 남기고 메모와 문의의 개인정보는 남기지 않는다`() {
        val id = saveInquiry(memo = "$token-이전 메모")

        val changed = data(call("PUT", "/content/inquiry/$id/status", mapOf("status" to "DONE", "memo" to "$token-새 메모")))

        assertThat(changed.text("status") to changed.text("adminMemo")).isEqualTo("DONE" to "$token-새 메모")
        val row = onlyRow("INQUIRY_STATUS_CHANGE", "INQUIRY")
        assertThat(row.targetId).isEqualTo(id.toString())
        assertThat(row.detail.path("before").leafTexts()).contains("RECEIVED").doesNotContain("DONE")
        assertThat(row.detail.path("after").leafTexts()).contains("DONE").doesNotContain("RECEIVED")
        assertThat(row.detail.valuesOf("memoChanged")).containsExactly("true")
        assertThat(row.detail.toString()).doesNotContain(token, INQUIRY_NAME, INQUIRY_PHONE, "@example.com")
    }

    @ParameterizedTest
    @CsvSource(
        nullValues = ["없음"],
        value = [
            "없음, 확인함, true",
            "확인함, 다시 확인함, true",
            "확인함, '', true",
            "확인함, 없음, false",
            "확인함, 확인함, false",
            "없음, 없음, false",
        ],
    )
    fun `문의 상태를 바꾸면 메모가 실제로 바뀌었는지를 참과 거짓으로 남긴다`(
        saved: String?,
        requested: String?,
        expected: String,
    ) {
        val id = saveInquiry(memo = saved)

        data(call("PUT", "/content/inquiry/$id/status", mapOf("status" to "DONE", "memo" to requested)))

        val row = onlyRow("INQUIRY_STATUS_CHANGE", "INQUIRY")
        assertThat(row.detail.valuesOf("memoChanged")).containsExactly(expected)
        assertThat(row.detail.toString()).doesNotContain("확인함")
    }

    @Test
    fun `상태는 그대로 두고 문의 메모만 바꿔도 메모를 바꾼 것으로 남긴다`() {
        val id = saveInquiry(memo = "$token-이전 메모", inquiryStatus = InquiryStatus.DONE)

        data(call("PUT", "/content/inquiry/$id/status", mapOf("status" to "DONE", "memo" to "$token-새 메모")))

        val row = onlyRow("INQUIRY_STATUS_CHANGE", "INQUIRY")
        assertThat(row.targetId).isEqualTo(id.toString())
        assertThat(row.detail.valuesOf("memoChanged")).containsExactly("true")
        assertThat(row.detail.toString()).doesNotContain(token)
    }

    @Test
    fun `공지를 등록하고 수정하고 삭제하면 그 공지를 대상으로 남기고 제목과 본문은 남기지 않는다`() {
        assertChangesAudited("/content/notice", "NOTICE", noticeBody(), mapOf("title" to "$token-새 제목", "body" to "$token-새 본문"))
    }

    @Test
    fun `FAQ를 등록하고 수정하고 삭제하면 그 FAQ를 대상으로 남기고 질문과 답변은 남기지 않는다`() {
        assertChangesAudited("/content/faq", "FAQ", faqBody(), mapOf("question" to "$token-새 질문", "answer" to "$token-새 답변"))
    }

    @Test
    fun `포트폴리오를 등록하고 수정하고 삭제하면 그 항목을 대상으로 남기고 제목과 설명은 남기지 않는다`() {
        assertChangesAudited(
            "/content/portfolio",
            "PORTFOLIO",
            portfolioBody(),
            mapOf("title" to "$token-새 제목", "description" to "$token-새 설명"),
        )
    }

    @Test
    fun `FAQ 순서를 바꾸면 대상 ID 없이 건수를 남긴다`() {
        val ids = saveFaqs(3)

        data(call("PUT", "/content/faq/order", mapOf("ids" to ids.reversed())))

        val row = onlyRow("FAQ_REORDER", "FAQ")
        assertThat(row.targetId).isNull()
        assertThat(row.detail.leafTexts()).contains("3")
        assertThat(row.detail.toString()).doesNotContain(token)
    }

    @Test
    fun `포트폴리오 순서를 바꾸면 대상 ID 없이 건수를 남긴다`() {
        val ids = savePortfolios(3)

        data(call("PUT", "/content/portfolio/order", mapOf("ids" to ids.reversed())))

        val row = onlyRow("PORTFOLIO_REORDER", "PORTFOLIO")
        assertThat(row.targetId).isNull()
        assertThat(row.detail.leafTexts()).contains("3")
        assertThat(row.detail.toString()).doesNotContain(token)
    }

    @Test
    fun `정류장 등록과 단가 변경이 실패하면 남기지 않는다`() {
        val priced = saveStop(price = 1_230_000)
        val unpriced = saveStop()
        val existing = newTestStop("$token-있던 정류장").also { stop -> inTransaction { stop.save() } }

        val responses = listOf(
            call("POST", "/stop/price", mapOf("stopId" to priced, "unitPrice" to 1_450_000)),
            call("PUT", "/stop/$unpriced/price", mapOf("unitPrice" to 1_450_000)),
            call("DELETE", "/stop/$unpriced/price"),
            call("POST", "/stop/simple", simpleStopBody(existing)),
        )

        assertRejectedWithoutAudit(responses)
    }

    @Test
    fun `정류장 일괄 등록이 실패하면 남기지 않는다`() {
        every { stopRegisterService.registerAllFromPublicApi() } throws BusinessException(StopResult.BULK_REGISTER_IN_PROGRESS)

        val response = call("POST", "/stop/register/bulk")

        assertThat(response.statusCode()).isEqualTo(409)
        assertRejectedWithoutAudit(listOf(response))
    }

    @Test
    fun `없는 등급표에 줄을 올리면 남기지 않는다`() {
        val rows = mapOf("rows" to listOf(gradeRow(1, newTestStop("$token-정류장"))))

        val response = call("POST", "/stop/grade-tables/${UUID.randomUUID()}/stops", rows)

        assertThat(response.statusCode()).isEqualTo(404)
        assertRejectedWithoutAudit(listOf(response))
    }

    @Test
    fun `문의 상태를 바꾸지 못하면 남기지 않는다`() {
        val id = saveInquiry()

        val responses = listOf(
            call("PUT", "/content/inquiry/${UUID.randomUUID()}/status", mapOf("status" to "DONE")),
            call("PUT", "/content/inquiry/$id/status", mapOf("status" to "NO_SUCH")),
        )

        assertRejectedWithoutAudit(responses)
    }

    @Test
    fun `공지와 FAQ와 포트폴리오를 바꾸지 못하면 남기지 않는다`() {
        saveFaqs(2)
        savePortfolios(2)
        val missing = UUID.randomUUID()
        val wrongOrder = mapOf("ids" to listOf(missing))

        val responses = listOf(
            call("POST", "/content/notice", noticeBody() + mapOf("imageKeys" to (1..11).map { "notice/$it.webp" })),
            call("PUT", "/content/notice/$missing", noticeBody()),
            call("DELETE", "/content/notice/$missing"),
            call("POST", "/content/faq", faqBody() + mapOf("category" to "NO_SUCH")),
            call("PUT", "/content/faq/$missing", faqBody()),
            call("DELETE", "/content/faq/$missing"),
            call("PUT", "/content/faq/order", wrongOrder),
            call("POST", "/content/portfolio", portfolioBody() + mapOf("category" to "NO_SUCH")),
            call("PUT", "/content/portfolio/$missing", portfolioBody()),
            call("DELETE", "/content/portfolio/$missing"),
            call("PUT", "/content/portfolio/order", wrongOrder),
        )

        assertRejectedWithoutAudit(responses)
    }

    @Test
    fun `회원별 계약 조회는 성공하면 열람을 남기고 조회가 실패하면 남기지 않는다`() {
        val memberId = saveAdminMember()
        every { contractFacade.getContractsByMemberId(memberId, any(), any()) } throws ServiceException(CommonResult.SERVICE_ERROR)

        val failed = call("GET", "/contract/member/$memberId")

        assertThat(failed.statusCode()).isEqualTo(500)
        assertThat(myRows()).isEmpty()

        every { contractFacade.getContractsByMemberId(memberId, any(), any()) } returns PageResult(emptyList(), 0, 20, 0)

        val found = data(call("GET", "/contract/member/$memberId"))

        assertThat(found.path("member").text("id")).isEqualTo(memberId.toString())
        assertThat(onlyRow("MEMBER_VIEW", "MEMBER").targetId).isEqualTo(memberId.toString())
    }

    @Test
    fun `문의 목록과 상세와 삭제의 응답과 감사 기록은 그대로다`() {
        val id = saveInquiry(memo = "$token-메모")

        val page = data(call("GET", "/content/inquiry?size=1"))
        val detail = data(call("GET", "/content/inquiry/$id"))
        val deleted = call("DELETE", "/content/inquiry/$id")

        val fields = listOf("id", "name", "phone", "email", "content", "status", "adminMemo", "clientIp", "createdAt")
        assertThat(page.names()).containsExactlyInAnyOrder("items", "totalCnt", "pageRows", "pageNum")
        assertThat(page.path("items").size()).isEqualTo(1)
        assertThat(detail.names()).containsExactlyInAnyOrderElementsOf(fields)
        assertThat(listOf("id", "name", "phone", "email", "content", "status", "adminMemo", "clientIp").map { detail.text(it) }).containsExactly(
            id.toString(),
            INQUIRY_NAME,
            INQUIRY_PHONE,
            "$token@example.com",
            "$token-문의 내용",
            "RECEIVED",
            "$token-메모",
            INQUIRY_IP,
        )
        data(deleted)
        assertThat(jsonMapper.readTree(deleted.body()).names()).doesNotContain("data")
        assertThat(call("GET", "/content/inquiry/$id").statusCode()).isEqualTo(404)

        val rows = myRows()
        assertThat(rows.map { it.action }).containsExactly("INQUIRY_SEARCH", "INQUIRY_VIEW", "INQUIRY_DELETE")
        assertThat(rows.map { it.targetType }).containsOnly("INQUIRY")
        assertThat(rows.map { it.targetId }).containsExactly(null, id.toString(), id.toString())
        assertThat(rows.map { it.detail.toString() }).containsExactly("""{"count":1}""", "{}", "{}")
    }

    /** 등록·수정·삭제가 만들어진 항목을 대상으로 한 줄씩 남고 글 내용은 남지 않는지 확인한다 */
    private fun assertChangesAudited(
        path: String,
        target: String,
        body: Map<String, Any?>,
        changes: Map<String, Any?>,
    ) {
        val id = data(call("POST", path, body)).text("id")
        data(call("PUT", "$path/$id", body + changes))
        data(call("DELETE", "$path/$id"))

        val rows = myRows()
        assertThat(rows.map { it.action }).containsExactly("${target}_CREATE", "${target}_CHANGE", "${target}_DELETE")
        assertThat(rows.map { it.targetType }).containsOnly(target)
        assertThat(rows.map { it.targetId }).containsOnly(id)
        assertThat(rows.joinToString { it.detail.toString() }).doesNotContain(token)
    }

    /** 요청이 모두 거절되고 이 관리자의 감사 기록이 하나도 없는지 확인한다 */
    private fun assertRejectedWithoutAudit(responses: List<HttpResponse<String>>) {
        assertThat(responses).allSatisfy { response ->
            assertThat(response.statusCode()).describedAs("${response.uri()} ${response.body()}").isBetween(400, 499)
        }
        assertThat(myRows()).isEmpty()
    }

    private data class AuditRow(
        val actorType: AuditActorType,
        val action: String,
        val targetType: String?,
        val targetId: String?,
        val result: AuditResult,
        val detail: JsonNode,
    )

    private fun myRows(): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq adminId.toString() }.orderBy(AuditLogTable.id).map {
            AuditRow(
                it[AuditLogTable.actorType],
                it[AuditLogTable.action],
                it[AuditLogTable.targetType],
                it[AuditLogTable.targetId],
                it[AuditLogTable.result],
                jsonMapper.readTree(it[AuditLogTable.detail] ?: "{}"),
            )
        }
    }

    /** 이 관리자가 남긴 기록이 이 동작의 성공 기록 한 줄뿐인지 확인하고 돌려준다 */
    private fun onlyRow(action: String, targetType: String): AuditRow {
        val rows = myRows()
        assertThat(rows.map { it.action to it.targetType }).containsExactly(action to targetType)
        assertThat(rows.single().actorType to rows.single().result).isEqualTo(AuditActorType.ADMIN to AuditResult.SUCCESS)

        return rows.single()
    }

    private fun saveStop(price: Long? = null): UUID = inTransaction {
        newTestStop("$token-정류장").save().also { id -> price?.let { StopPriceEntity.create(id, BigDecimal.valueOf(it), null) } }
    }

    private fun saveInquiry(memo: String? = null, inquiryStatus: InquiryStatus = InquiryStatus.RECEIVED): UUID = inTransaction {
        val request = InquiryCreateRequest(INQUIRY_NAME, INQUIRY_PHONE, "$token@example.com", "$token-문의 내용", true)
        val inquiry = InquiryEntity.create(request, INQUIRY_IP)
        inquiry.adminMemo = memo
        inquiry.status = inquiryStatus
        inquiry.id.value
    }

    private fun saveFaqs(count: Int): List<UUID> = inTransaction {
        (1..count).map { FaqEntity.create(FaqCommand("MEDIA", "$token-질문 $it", "$token-답변"), FaqCategory.MEDIA, it).id.value }
    }

    private fun savePortfolios(count: Int): List<UUID> = inTransaction {
        (1..count).map {
            val command = PortfolioCommand("$token-제목 $it", "ETC", null, "portfolio/$token-$it.webp", "portfolio/$token-${it}_thumb.webp")
            PortfolioEntity.create(command, PortfolioCategory.ETC, it).id.value
        }
    }

    private fun saveAdminMember(): UUID = inTransaction {
        val role = RoleEntity.find { RoleTable.name eq MemberType.ADMIN_USER.name }.firstOrNull()
            ?: RoleEntity.create(MemberType.ADMIN_USER.name, MemberType.ADMIN_USER.displayName)
        val member = MemberEntity.createAdmin(token, "encoded", "$token@example.com", "01000000000", "테스트 관리자")
        MemberRoleEntity.create(member, role)
        member.id.value
    }

    private fun createGradeTable(): String =
        data(call("POST", "/stop/grade-tables", mapOf("baseDate" to "2026-12-01", "declaredCount" to 5))).text("id")

    private fun gradeRow(lineNo: Int, stop: TestStop): Map<String, Any?> =
        mapOf("lineNo" to lineNo, "stopId" to stop.stopId, "arsNo" to stop.arsNo, "stopName" to stop.name, "grade" to "SSA")

    private fun simpleStopBody(stop: TestStop): Map<String, Any?> = mapOf(
        "stopId" to stop.stopId,
        "stopName" to stop.name,
        "xCrd" to "127.0",
        "yCrd" to "37.5",
        "arsNo" to stop.arsNo,
        "stopsType" to "CENTER_LANE",
    )

    private fun noticeBody(): Map<String, Any?> = mapOf("title" to "$token-제목", "body" to "$token-본문")

    private fun faqBody(): Map<String, Any?> = mapOf("category" to "MEDIA", "question" to "$token-질문", "answer" to "$token-답변")

    private fun portfolioBody(): Map<String, Any?> = mapOf(
        "title" to "$token-제목",
        "category" to "ETC",
        "description" to "$token-설명",
        "imageKey" to "portfolio/$adminId.webp",
        "thumbnailKey" to "portfolio/${adminId}_thumb.webp",
    )

    /** 성공 응답인지 확인하고 data를 돌려준다 */
    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun JsonNode.text(name: String): String = path(name).asString()

    private fun JsonNode.names(): Set<String> = propertyNames().toSet()

    private fun JsonNode.childNodes(): List<JsonNode> = if (isArray) (0 until size()).map { get(it) } else names().map { get(it) }

    /** 안쪽까지 내려가 null이 아닌 값을 모두 글자로 모은다 */
    private fun JsonNode.leafTexts(): List<String> = when {
        isNull || isMissingNode -> emptyList()
        isContainer -> childNodes().flatMap { it.leafTexts() }
        else -> listOf(asString())
    }

    /** 숫자인 값을 소수 자리의 0을 뺀 글자로 모은다 */
    private fun JsonNode.amounts(): List<String> =
        leafTexts().mapNotNull { it.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() }

    /** 어느 깊이에 있든 이름이 같은 칸의 값을 모은다 */
    private fun JsonNode.valuesOf(name: String): List<String> =
        names().flatMap { key -> if (key == name) listOf(text(key)) else path(key).valuesOf(name) }

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        session.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val INQUIRY_NAME = "테스트문의자"
        const val INQUIRY_PHONE = "010-0000-0000"
        const val INQUIRY_IP = "192.0.2.10"
    }
}
