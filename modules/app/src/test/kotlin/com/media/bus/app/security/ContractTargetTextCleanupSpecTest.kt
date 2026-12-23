package com.media.bus.app.security

import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.ThreadLocalRandom

/** 계약 대상 이름·주소의 앞뒤 공백 정리, 정리한 뒤의 검증, 공백과 대소문자를 무시하는 검색, 감사 로그의 바뀐 칸을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("계약 대상 이름과 주소 다듬기")
class ContractTargetTextCleanupSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val adminId = UUID.randomUUID()
    private val token = UUID.randomUUID().toString().take(8)
    private val master by lazy {
        sessionRepository.logIn(
            MemberPrincipal(
                adminId,
                MemberType.ADMIN_MASTER,
                true,
                setOf(Permission.READ, Permission.WRITE, Permission.MANAGE),
                LoginSite.ADMIN,
            ),
        )
    }

    @BeforeEach
    fun setUp() {
        inTransaction { createAdminTestTables() }
    }

    @Test
    fun `등록은 이름과 주소의 앞뒤 공백과 전각 공백과 NBSP와 줄바꿈을 없애고 가운데 공백은 그대로 둔다`() {
        val name = "앞뒤-$token 가운데  공백 이름"
        val address = "가상시 나동  $token 1층"

        val target = created(
            name = " $FULL_WIDTH$NBSP\r\n$name\n$NBSP$FULL_WIDTH ",
            address = "\n$FULL_WIDTH$address $NBSP\r\n",
            memo = "메모-$token",
        )

        assertThat(listOf(target.text("name"), target.text("address"))).containsExactly(name, address)
        assertSameTarget(find(target.text("id")), target)
    }

    @Test
    fun `수정도 이름과 주소의 앞뒤 공백과 전각 공백과 NBSP와 줄바꿈을 없애고 가운데 공백은 그대로 둔다`() {
        val target = created(name = "수정전-$token", address = "수정전주소-$token")
        val id = target.text("id")
        val name = "수정후-$token 가운데  공백"
        val address = "가상시 다동  $token 2층"

        val updated = data(
            call(
                "PUT",
                "/$id",
                updateBody(name = "$NBSP\n $name$FULL_WIDTH\r\n", address = "$FULL_WIDTH $address\n$NBSP", status = "ACTIVE"),
            ),
        )

        assertThat(listOf(updated.text("id"), updated.text("name"), updated.text("address"))).containsExactly(id, name, address)
        assertSameTarget(find(id), updated)
    }

    @Test
    fun `정리한 뒤 비는 이름은 등록과 수정 모두 400이고 저장되지 않는다`() {
        val blanks = listOf(FULL_WIDTH, NBSP, "$FULL_WIDTH$NBSP", " \r\n$FULL_WIDTH $NBSP\n")
        val target = created(name = "빈이름수정-$token", address = "빈이름주소-$token")
        val id = target.text("id")
        val before = totalCount()

        blanks.forEach { blank ->
            assertRejected(400, "00260", call("POST", "", createBody(name = blank)))
            assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = blank, address = "빈이름주소-$token", status = "ACTIVE")))
        }

        assertThat(totalCount()).isEqualTo(before)
        assertSameTarget(find(id), target)
    }

    @Test
    fun `이름 길이 100은 정리한 뒤에 보아 앞뒤 공백을 뺀 100자는 받고 101자는 400이다`() {
        val hundred = "가".repeat(100 - token.length) + token
        val otherHundred = "다".repeat(100 - token.length) + token
        val over = "나".repeat(101 - token.length) + token

        val target = created(name = " $FULL_WIDTH\n$hundred$NBSP\r\n ")
        val id = target.text("id")
        val updated = data(call("PUT", "/$id", updateBody(name = "$NBSP$otherHundred\n$FULL_WIDTH", status = "ACTIVE")))
        val before = totalCount()

        assertThat(target.text("name")).isEqualTo(hundred).hasSize(100)
        assertThat(updated.text("name")).isEqualTo(otherHundred).hasSize(100)
        assertRejected(400, "00260", call("POST", "", createBody(name = " $over$FULL_WIDTH")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "$FULL_WIDTH$over ", status = "ACTIVE")))
        assertThat(totalCount()).isEqualTo(before)
        assertSameTarget(find(id), updated)
    }

    @Test
    fun `정리한 뒤 비는 주소는 등록과 수정 모두 비운 것으로 저장한다`() {
        val blanks = listOf("", "   ", FULL_WIDTH, "$NBSP\n", " \r\n$FULL_WIDTH $NBSP")

        val stored = blanks.mapIndexed { index, blank -> created(name = "빈주소$index-$token", address = blank) }
        val target = created(name = "주소비움-$token", address = "지울주소-$token")
        val cleared = blanks.map { blank ->
            data(call("PUT", "/${target.text("id")}", updateBody(name = "주소비움-$token", address = blank, status = "ACTIVE")))
        }

        assertThat(stored).allMatch { it.isAbsent("address") }
        assertThat(stored.map { find(it.text("id")) }).allMatch { it.isAbsent("address") }
        assertThat(cleared).allMatch { it.isAbsent("address") }
        assertThat(find(target.text("id")).isAbsent("address")).isTrue()
    }

    @Test
    fun `이름은 검색어와 이름의 공백을 무시하고 찾는다`() {
        val spaced = created(name = "테스트 병원 $token").text("id")
        val joined = created(name = "붙인병원$token").text("id")

        assertThat(idsOf(search("keyword=${encode("테스트병원$token")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("테 스트병원 $token")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("테스트 병원 $token")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("붙인 병원 $token")}"))).containsExactly(joined)
        listOf("테스트병원", "테 스트병원", "테스트 병원").forEach { keyword ->
            assertThat(idsOf(search("keyword=${encode(keyword)}&size=100"))).describedAs(keyword).contains(spaced)
        }
    }

    @Test
    fun `주소도 검색어와 주소의 공백을 무시하고 찾는다`() {
        val spaced = created(name = "주소공백-$token", address = "가상시 나동 $token 1층").text("id")
        val joined = created(name = "주소붙임-$token", address = "붙인주소$token").text("id")

        assertThat(idsOf(search("keyword=${encode("가상시나동${token}1층")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("가상 시나동 ${token}1 층")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("가상시 나동 $token 1층")}"))).containsExactly(spaced)
        assertThat(idsOf(search("keyword=${encode("붙인 주소 $token")}"))).containsExactly(joined)
    }

    @Test
    fun `영문 이름과 주소는 대소문자를 가리지 않고 찾는다`() {
        val byName = created(name = "Mixed Case Clinic $token").text("id")
        val byAddress = created(name = "영문주소-$token", address = "Sample Tower $token B1").text("id")

        assertThat(idsOf(search("keyword=${encode("mixed case clinic $token")}"))).containsExactly(byName)
        assertThat(idsOf(search("keyword=${encode("MIXEDCASECLINIC${token.uppercase()}")}"))).containsExactly(byName)
        assertThat(idsOf(search("keyword=${encode("sample tower $token b1")}"))).containsExactly(byAddress)
        assertThat(idsOf(search("keyword=${encode("SAMPLETOWER${token.uppercase()}B1")}"))).containsExactly(byAddress)
    }

    @Test
    fun `검색어 안의 전각 공백과 NBSP도 공백으로 보고 무시한다`() {
        val target = created(name = "전각검색 병원 $token", address = "가상시 라동 $token").text("id")

        assertThat(idsOf(search("keyword=${encode("전각검색$FULL_WIDTH 병원$NBSP$token")}"))).containsExactly(target)
        assertThat(idsOf(search("keyword=${encode("$FULL_WIDTH 전각검색병원$token$NBSP")}"))).containsExactly(target)
        assertThat(idsOf(search("keyword=${encode("가상시${FULL_WIDTH}라동$NBSP$token")}"))).containsExactly(target)
    }

    @Test
    fun `공백만 있는 검색어는 검색어가 없는 것과 같다`() {
        val active = created(name = "공백검색어-$token").text("id")
        val stopped = created(name = "공백검색어중지-$token").text("id")
        data(call("PUT", "/$stopped", updateBody(name = "공백검색어중지-$token", status = "INACTIVE")))
        val all = search("size=100")
        val inactive = search("status=INACTIVE&size=100")

        listOf("   ", FULL_WIDTH, NBSP, " $FULL_WIDTH$NBSP ").forEach { blank ->
            val keyword = "keyword=${encode(blank)}"

            assertThat(pageOf(search("$keyword&size=100"))).describedAs(blank).isEqualTo(pageOf(all))
            assertThat(pageOf(search("$keyword&status=INACTIVE&size=100"))).describedAs(blank).isEqualTo(pageOf(inactive))
        }
        assertThat(idsOf(all)).contains(active, stopped)
        assertThat(idsOf(inactive)).contains(stopped).doesNotContain(active)
    }

    @Test
    fun `사업자등록번호는 하이픈을 넣어도 빼도 일부로도 지금처럼 찾는다`() {
        val digits = newBusinessNo()
        val target = created(name = "번호 검색 $token", businessNo = digits.otherHyphen()).text("id")
        val other = created(name = "다른 번호 $token", businessNo = newBusinessNo()).text("id")

        listOf(digits, digits.standardHyphen(), digits.otherHyphen()).forEach { keyword ->
            assertThat(idsOf(search("keyword=${encode(keyword)}&size=100"))).describedAs(keyword).contains(target).doesNotContain(other)
        }
        listOf(digits.substring(2, 9), "${digits.substring(3, 5)}-${digits.substring(5, 9)}").forEach { keyword ->
            assertThat(idsOf(search("keyword=${encode(keyword)}&size=100"))).describedAs(keyword).contains(target)
        }
    }

    @Test
    fun `퍼센트와 밑줄은 검색어에서 글자 그대로 찾는다`() {
        val literal = created(name = "할인%가격_표-$token", address = "가상%번지_$token").text("id")
        val lookalike = created(name = "할인X가격Y표-$token", address = "가상X번지Y$token").text("id")

        assertThat(idsOf(search("keyword=${encode("할인%가격")}&size=100"))).contains(literal).doesNotContain(lookalike)
        assertThat(idsOf(search("keyword=${encode("가격_표-$token")}"))).containsExactly(literal)
        assertThat(idsOf(search("keyword=${encode("가상%번지_$token")}"))).containsExactly(literal)
    }

    @Test
    fun `앞뒤 공백만 붙여 보낸 이름과 주소는 감사 로그의 바뀐 칸에 들어가지 않는다`() {
        val digits = newBusinessNo()
        val name = "감사정리-$token"
        val address = "감사 주소 $token"
        val id = created(name = name, businessNo = digits, address = address, memo = "메모-$token").text("id")

        data(
            call(
                "PUT",
                "/$id",
                updateBody(" $FULL_WIDTH$name\n", digits, "$NBSP$address \r\n", "바뀐메모-$token", "ACTIVE"),
            ),
        )
        data(call("PUT", "/$id", updateBody("$name$FULL_WIDTH", digits, "\n$address", "바뀐메모-$token", "INACTIVE")))
        data(call("PUT", "/$id", updateBody("$NBSP$name ", digits, "$address$FULL_WIDTH", "바뀐메모-$token", "INACTIVE")))
        val fields = auditRows()
            .filter { it.action == "CONTRACT_TARGET_CHANGE" && it.targetId == id }
            .map { it.fieldNames() }

        assertThat(fields.filter { it.isNotEmpty() }).containsExactly(setOf("memo"), setOf("status"))
        assertThat(listOf("name", "address").map { find(id).text(it) }).containsExactly(name, address)
    }

    private data class AuditRow(
        val action: String,
        val targetId: String?,
        val detail: String,
    )

    /** detail JSON의 값(키가 아닌 것)에서 칸 이름만 골라낸다 */
    private fun AuditRow.fieldNames(): Set<String> =
        jsonMapper.readTree(detail.ifBlank { "{}" }).leafTexts()
            .flatMap { it.split(Regex("[^A-Za-z]+")) }
            .filter { it in FIELD_NAMES }
            .toSet()

    private fun auditRows(): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq adminId.toString() }.orderBy(AuditLogTable.id).map {
            AuditRow(it[AuditLogTable.action], it[AuditLogTable.targetId], it[AuditLogTable.detail].orEmpty())
        }
    }

    private fun JsonNode.leafTexts(): List<String> = when {
        isArray -> toList().flatMap { it.leafTexts() }
        isObject -> propertyNames().flatMap { path(it).leafTexts() }
        else -> listOf(asString())
    }

    private fun created(
        name: String,
        businessNo: String? = null,
        address: String? = null,
        memo: String? = null,
    ): JsonNode {
        val response = call("POST", "", createBody(name, businessNo, address, memo))
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)

        return data(response)
    }

    private fun find(id: String): JsonNode = data(call("GET", "/$id"))

    /** 등록 일시는 DB 정밀도 차이가 있을 수 있어 1초 안이면 같다고 보고 나머지 칸은 글자까지 같아야 한다 */
    private fun assertSameTarget(actual: JsonNode, expected: JsonNode) {
        assertThat(actual.textsWithoutTime()).isEqualTo(expected.textsWithoutTime())
        val gap = Duration.between(OffsetDateTime.parse(expected.text("createdAt")), OffsetDateTime.parse(actual.text("createdAt"))).abs()
        assertThat(gap).isLessThan(Duration.ofSeconds(1))
    }

    private fun JsonNode.textsWithoutTime(): Map<String, String> = propertyNames().filter { it != "createdAt" }.associateWith { text(it) }

    private fun search(query: String): JsonNode = data(call("GET", "?$query"))

    private fun totalCount(): Long = search("size=1").path("totalCnt").asLong()

    private fun idsOf(page: JsonNode): List<String> = page.path("items").toList().map { it.text("id") }

    /** 전체 개수와 받은 항목 ID 순서 */
    private fun pageOf(page: JsonNode): Pair<Long, List<String>> = page.path("totalCnt").asLong() to idsOf(page)

    private fun createBody(
        name: String,
        businessNo: String? = null,
        address: String? = null,
        memo: String? = null,
    ): Map<String, Any?> = mapOf("name" to name, "businessNo" to businessNo, "address" to address, "memo" to memo)

    private fun updateBody(
        name: String,
        businessNo: String? = null,
        address: String? = null,
        memo: String? = null,
        status: String,
    ): Map<String, Any?> = createBody(name, businessNo, address, memo) + ("status" to status)

    /** 다른 테스트와 겹치지 않는 지어낸 숫자 10자리 */
    private fun newBusinessNo(): String = ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L).toString()

    private fun String.standardHyphen(): String = "${substring(0, 3)}-${substring(3, 5)}-${substring(5)}"

    private fun String.otherHyphen(): String = "${substring(0, 2)}-${substring(2, 6)}-${substring(6)}"

    private fun JsonNode.text(name: String): String = path(name).asString()

    private fun JsonNode.isAbsent(name: String): Boolean = path(name).let { it.isMissingNode || it.isNull }

    /** 공백을 +가 아닌 %20으로 보낸다 */
    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    /** 성공 응답인지 확인하고 data를 돌려준다 */
    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        val body = jsonMapper.readTree(response.body())
        assertThat(body.text("code")).describedAs(response.body()).isEqualTo("00000")

        return body.path("data")
    }

    private fun assertRejected(
        status: Int,
        code: String,
        response: HttpResponse<String>,
    ) {
        val actual = if (response.body().startsWith("{")) jsonMapper.readTree(response.body()).text("code") else ""
        assertThat(response.statusCode() to actual).describedAs(response.body()).isEqualTo(status to code)
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/reservation/contract-targets$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        master.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {

        const val FULL_WIDTH = "\u3000"
        const val NBSP = "\u00A0"
        val FIELD_NAMES = setOf("name", "businessNo", "address", "memo", "status")
    }
}
