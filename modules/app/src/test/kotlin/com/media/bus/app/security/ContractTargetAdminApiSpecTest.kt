package com.media.bus.app.security

import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.layout.PatternLayout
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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

/** 계약 대상 관리 API의 권한, 응답 칸, 사업자등록번호 정리, 검색, 사용 중지, 감사 기록, 접근 로그를 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("계약 대상 관리 API")
class ContractTargetAdminApiSpecTest {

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
    private val master by lazy { logIn(MemberType.ADMIN_MASTER) }

    @BeforeEach
    fun setUp() {
        inTransaction { createAdminTestTables() }
    }

    @Test
    fun `일반 관리자와 관리 권한이 없는 관리자와 파트너와 회원은 모든 계약 대상 API가 403이다`() {
        val target = created(name = "대상-$token")
        val id = target.text("id")
        val unique = "막힌등록-$token"
        val logins = mapOf(
            "일반 관리자" to logIn(MemberType.ADMIN_USER, Permission.entries.toSet()),
            "관리 권한 없는 최고 관리자" to logIn(MemberType.ADMIN_MASTER, setOf(Permission.READ, Permission.WRITE, Permission.DELETE)),
            "관리 권한 없는 개발자 관리자" to logIn(MemberType.ADMIN_DEVELOPER, setOf(Permission.READ, Permission.WRITE, Permission.DELETE)),
            "파트너" to logIn(MemberType.PARTNER, setOf(Permission.READ, Permission.WRITE), LoginSite.ADMIN),
            "회원" to logIn(MemberType.MEMBER, setOf(Permission.READ, Permission.WRITE), LoginSite.USER),
        )

        logins.forEach { (who, login) ->
            val statuses = listOf(
                call("GET", "", login = login),
                call("GET", "/$id", login = login),
                call("POST", "", mapOf("name" to unique), login),
                call("PUT", "/$id", updateBody(name = "바꾼-$token", status = "INACTIVE"), login),
            ).map { it.statusCode() }

            assertThat(statuses).describedAs(who).containsExactly(403, 403, 403, 403)
        }
        assertSameTarget(find(id), target)
        assertThat(idsOf(search("keyword=${encode(unique)}"))).isEmpty()
    }

    @Test
    fun `개발자 관리자는 계약 대상을 등록하고 찾고 고친다`() {
        val developer = logIn(MemberType.ADMIN_DEVELOPER)

        val target = created(name = "개발자등록-$token", login = developer)
        val id = target.text("id")
        val updated = data(call("PUT", "/$id", updateBody(name = "개발자수정-$token", status = "ACTIVE"), developer))

        assertThat(updated.text("name")).isEqualTo("개발자수정-$token")
        assertSameTarget(data(call("GET", "/$id", login = developer)), updated)
        assertThat(idsOf(data(call("GET", "?keyword=${encode("개발자수정-$token")}", login = developer)))).containsExactly(id)
    }

    @Test
    fun `이름만으로 등록되고 응답은 계약의 칸 이름이다`() {
        val nameOnly = created(name = "이름만-$token")
        val businessNo = newBusinessNo()
        val full = created(name = "모두-$token", businessNo = businessNo, address = "주소-$token", memo = "메모-$token")

        assertThat(listOf(nameOnly.text("name"), nameOnly.text("status"))).containsExactly("이름만-$token", "ACTIVE")
        assertThat(listOf("businessNo", "address", "memo")).allMatch { nameOnly.isAbsent(it) }
        assertThat(UUID.fromString(nameOnly.text("id"))).isNotNull()
        assertThat(full.propertyNames()).containsExactlyInAnyOrder("id", "name", "businessNo", "address", "memo", "status", "createdAt")
        assertThat(listOf("name", "businessNo", "address", "memo", "status").map { full.text(it) })
            .containsExactly("모두-$token", businessNo, "주소-$token", "메모-$token", "ACTIVE")
        assertThat(OffsetDateTime.parse(full.text("createdAt"))).isNotNull()
        assertSameTarget(find(full.text("id")), full)
        assertSameTarget(find(nameOnly.text("id")), nameOnly)
    }

    @Test
    fun `같은 이름과 같은 사업자등록번호도 따로 등록되고 ID가 다르다`() {
        val name = "같은이름-$token"
        val businessNo = newBusinessNo()

        val first = created(name = name, businessNo = businessNo)
        val second = created(name = name, businessNo = businessNo.standardHyphen())
        val third = created(name = name)

        assertThat(listOf(first, second, third).map { it.text("id") }).doesNotHaveDuplicates()
        assertThat(listOf(first, second).map { it.text("businessNo") }).containsOnly(businessNo)
        assertThat(idsOf(search("keyword=${encode(name)}"))).containsExactlyInAnyOrder(first.text("id"), second.text("id"), third.text("id"))
    }

    @Test
    fun `사업자등록번호는 하이픈 위치와 상관없이 숫자 10자리로 저장하고 빈 문자열은 비운 것으로 본다`() {
        val digits = newBusinessNo()
        val forms = listOf(digits, digits.standardHyphen(), digits.otherHyphen())

        val stored = forms.mapIndexed { index, form -> created(name = "번호$index-$token", businessNo = form) }
        val empty = created(name = "빈번호-$token", businessNo = "")

        assertThat(stored.map { it.text("businessNo") }).containsOnly(digits)
        assertThat(stored.map { find(it.text("id")).text("businessNo") }).containsOnly(digits)
        assertThat(empty.isAbsent("businessNo")).isTrue()
        assertThat(find(empty.text("id")).isAbsent("businessNo")).isTrue()
    }

    @Test
    fun `사업자등록번호가 숫자 10자리가 아니면 400이고 등록되지 않는다`() {
        val digits = newBusinessNo()
        val invalid = listOf(
            digits.take(9),
            digits + "1",
            digits.take(8) + "ab",
            digits.take(9).let { "${it.substring(0, 3)}-${it.substring(3, 5)}-${it.substring(5)}" },
            (digits + "1").standardHyphen(),
        )

        invalid.forEachIndexed { index, businessNo ->
            assertRejected(400, "00260", call("POST", "", createBody(name = "잘못된번호$index-$token", businessNo = businessNo)))
        }
        assertThat(invalid.indices.flatMap { idsOf(search("keyword=${encode("잘못된번호$it-$token")}")) }).isEmpty()
    }

    @Test
    fun `이름은 비우지 못하고 100자까지 받고 주소는 200자 메모는 500자까지 받는다`() {
        val longest = created(name = "가".repeat(100 - token.length) + token, address = "나".repeat(200), memo = "다".repeat(500))

        assertThat(longest.text("name")).hasSize(100)
        assertThat(longest.text("address")).hasSize(200)
        assertThat(longest.text("memo")).hasSize(500)
        assertRejected(400, "00260", call("POST", "", createBody(name = "")))
        assertRejected(400, "00260", call("POST", "", createBody(name = "   ")))
        assertRejected(400, "00260", call("POST", "", createBody(name = "라".repeat(101 - token.length) + token)))
        assertRejected(400, "00260", call("POST", "", createBody(name = "주소초과-$token", address = "나".repeat(201))))
        assertRejected(400, "00260", call("POST", "", createBody(name = "메모초과-$token", memo = "다".repeat(501))))
        assertThat(idsOf(search("keyword=$token"))).containsExactly(longest.text("id"))
    }

    @Test
    fun `수정은 모든 칸을 새 값으로 바꾸고 사업자등록번호를 같은 규칙으로 정리한다`() {
        val target = created(name = "수정전-$token", businessNo = newBusinessNo(), address = "주소-$token", memo = "메모-$token")
        val id = target.text("id")
        val newDigits = newBusinessNo()

        val hyphenated = data(call("PUT", "/$id", updateBody(name = "수정후-$token", businessNo = newDigits.otherHyphen(), status = "ACTIVE")))
        val cleared = data(call("PUT", "/$id", updateBody(name = "비운뒤-$token", businessNo = "", status = "ACTIVE")))

        assertThat(listOf(hyphenated.text("id"), hyphenated.text("name"), hyphenated.text("businessNo")))
            .containsExactly(id, "수정후-$token", newDigits)
        assertThat(listOf("address", "memo")).allMatch { hyphenated.isAbsent(it) }
        assertThat(cleared.isAbsent("businessNo")).isTrue()
        assertSameTarget(find(id), cleared)
    }

    @Test
    fun `수정 값이 형식에 맞지 않으면 400이고 바뀌지 않는다`() {
        val digits = newBusinessNo()
        val target = created(name = "그대로-$token", businessNo = digits)
        val id = target.text("id")

        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "그대로-$token", businessNo = digits.take(9), status = "ACTIVE")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "그대로-$token", businessNo = digits + "1", status = "ACTIVE")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "", businessNo = digits, status = "ACTIVE")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "마".repeat(101), businessNo = digits, status = "ACTIVE")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "그대로-$token", businessNo = digits, status = "DELETED")))
        assertRejected(400, "00260", call("PUT", "/$id", updateBody(name = "그대로-$token", businessNo = digits, status = "")))
        assertSameTarget(find(id), target)
    }

    @Test
    fun `없는 계약 대상을 찾거나 고치면 R0018이다`() {
        val unknown = UUID.randomUUID()

        assertRejected(404, "R0018", call("GET", "/$unknown"))
        assertRejected(404, "R0018", call("PUT", "/$unknown", updateBody(name = "없는대상-$token", status = "ACTIVE")))
        assertThat(idsOf(search("keyword=${encode("없는대상-$token")}"))).isEmpty()
    }

    @Test
    fun `사용 중지는 수정으로 하고 사용 중지된 대상도 상세에 보이며 삭제 API는 없다`() {
        val target = created(name = "중지할대상-$token", businessNo = newBusinessNo())
        val id = target.text("id")

        val stopped = data(call("PUT", "/$id", updateBody(name = "중지할대상-$token", businessNo = target.text("businessNo"), status = "INACTIVE")))
        val delete = call("DELETE", "/$id")

        assertThat(stopped.text("status")).isEqualTo("INACTIVE")
        assertThat(delete.statusCode()).describedAs(delete.body()).isIn(404, 405)
        assertSameTarget(find(id), stopped)
    }

    @Test
    fun `이름과 주소와 사업자등록번호의 일부로 찾고 하이픈을 넣은 번호로도 찾는다`() {
        val digits = newBusinessNo()
        val nameToken = "이름${UUID.randomUUID().toString().take(8)}"
        val addressToken = "주소${UUID.randomUUID().toString().take(8)}"
        val target = created(name = "가나 병원 $nameToken 본원", businessNo = digits.standardHyphen(), address = "서울 $addressToken 1층")
        val other = created(name = "다른 병원 $token", businessNo = newBusinessNo(), address = "부산 $token")
        val id = target.text("id")

        assertThat(idsOf(search("keyword=${encode(nameToken)}"))).containsExactly(id)
        assertThat(idsOf(search("keyword=${encode(addressToken)}"))).containsExactly(id)
        assertThat(idsOf(search("keyword=$digits"))).contains(id).doesNotContain(other.text("id"))
        assertThat(idsOf(search("keyword=${digits.standardHyphen()}"))).contains(id).doesNotContain(other.text("id"))
        assertThat(idsOf(search("keyword=${digits.substring(2, 8)}"))).contains(id)
    }

    @Test
    fun `목록은 최근 등록순이고 상태로 거르며 검색어와 상태를 함께 쓰면 둘 다 맞는 것만 나온다`() {
        val first = created(name = "순서-$token-1")
        val second = created(name = "순서-$token-2")
        val third = created(name = "순서-$token-3")
        data(call("PUT", "/${second.text("id")}", updateBody(name = "순서-$token-2", status = "INACTIVE")))
        val keyword = "keyword=${encode("순서-$token")}"
        val inactive = search("status=INACTIVE&size=100")

        assertThat(idsOf(search(keyword))).containsExactly(third.text("id"), second.text("id"), first.text("id"))
        assertThat(idsOf(search("$keyword&status=ACTIVE"))).containsExactly(third.text("id"), first.text("id"))
        assertThat(idsOf(search("$keyword&status=INACTIVE"))).containsExactly(second.text("id"))
        assertThat(idsOf(inactive)).contains(second.text("id")).doesNotContain(first.text("id"), third.text("id"))
        assertThat(inactive.path("items").toList().map { it.text("status") }).containsOnly("INACTIVE")
        assertRejected(400, "00260", call("GET", "?$keyword&status=DELETED"))
    }

    @Test
    fun `목록은 쪽 번호가 0부터이고 쪽 크기는 기본 20이다`() {
        val targets = (1..3).map { created(name = "쪽-$token-$it") }
        val keyword = "keyword=${encode("쪽-$token")}"

        val first = search("$keyword&size=2")
        val second = search("$keyword&size=2&page=1")
        val default = search(keyword)

        assertThat(first.propertyNames()).containsExactlyInAnyOrder("items", "totalCnt", "pageRows", "pageNum")
        assertThat(idsOf(first) + idsOf(second)).containsExactlyElementsOf(targets.reversed().map { it.text("id") })
        assertThat(listOf(first, second).map { page -> listOf("totalCnt", "pageRows", "pageNum").map { page.path(it).asInt() } })
            .containsExactly(listOf(3, 2, 0), listOf(3, 2, 1))
        assertThat(listOf("pageRows", "pageNum").map { default.path(it).asInt() }).containsExactly(20, 0)
    }

    @Test
    fun `쪽 크기는 1부터 100까지이고 범위 밖은 400이거나 범위 안으로 맞춘다`() {
        val name = "많은대상-$token"
        repeat(101) { created(name = "$name-$it") }
        val keyword = "keyword=${encode(name)}"

        val one = search("$keyword&size=1")
        val hundred = search("$keyword&size=100")
        val zero = call("GET", "?$keyword&size=0")
        val over = call("GET", "?$keyword&size=101")

        assertThat(one.path("items").size() to one.path("totalCnt").asLong()).isEqualTo(1 to 101L)
        assertThat(hundred.path("items").size()).isEqualTo(100)
        assertThat(clampedOrRejected(zero)).describedAs(zero.body()).isIn("400", "1")
        assertThat(clampedOrRejected(over)).describedAs(over.body()).isIn("400", "100")
    }

    @Test
    fun `등록과 수정은 대상 ID와 바뀐 칸 이름만 감사 로그에 남기고 이름과 번호와 주소와 메모 값은 남기지 않는다`() {
        val digits = newBusinessNo()
        val newDigits = newBusinessNo()
        val values = listOf(
            "감사이름-$token",
            "감사주소-$token",
            "감사메모-$token",
            "바뀐주소-$token",
            "바뀐메모-$token",
            digits,
            digits.standardHyphen(),
            newDigits,
            newDigits.otherHyphen(),
        )
        val target = created(name = values[0], businessNo = digits.standardHyphen(), address = values[1], memo = values[2])
        val id = target.text("id")
        data(
            call(
                "PUT",
                "/$id",
                updateBody(name = values[0], businessNo = digits.otherHyphen(), address = values[3], memo = values[4], status = "ACTIVE"),
            ),
        )
        data(
            call(
                "PUT",
                "/$id",
                updateBody(name = values[0], businessNo = newDigits.otherHyphen(), address = values[3], memo = values[4], status = "INACTIVE"),
            ),
        )
        search("keyword=${encode(values[0])}")
        search("keyword=$newDigits")

        val rows = auditRows().filter { it.action in setOf("CONTRACT_TARGET_CREATE", "CONTRACT_TARGET_CHANGE") }
        val changes = rows.filter { it.action == "CONTRACT_TARGET_CHANGE" }

        assertThat(rows.map { Triple(it.action, it.targetType, it.targetId) }).containsExactly(
            Triple("CONTRACT_TARGET_CREATE", "CONTRACT_TARGET", id),
            Triple("CONTRACT_TARGET_CHANGE", "CONTRACT_TARGET", id),
            Triple("CONTRACT_TARGET_CHANGE", "CONTRACT_TARGET", id),
        )
        assertThat(changes.map { it.fieldNames() }).containsExactly(setOf("address", "memo"), setOf("businessNo", "status"))
        assertThat(auditRows().map { it.detail }).allSatisfy { detail -> assertThat(detail).doesNotContain(values) }
    }

    @Test
    fun `계약 대상 API의 요청과 응답 본문과 검색어는 DEBUG 로그에도 남지 않는다`() {
        val digits = newBusinessNo()
        val values = listOf("로그이름-$token", "로그주소-$token", "로그메모-$token", "로그수정메모-$token", "로그검색-$token", "로그거절-$token")

        val logs = logsOf {
            val target = created(name = values[0], businessNo = digits.standardHyphen(), address = values[1], memo = values[2])
            search("keyword=${encode(values[4])}")
            search("keyword=${encode(values[0])}")
            data(call("GET", "/${target.text("id")}"))
            data(
                call(
                    "PUT",
                    "/${target.text("id")}",
                    updateBody(name = values[0], businessNo = digits, address = values[1], memo = values[3], status = "ACTIVE"),
                ),
            )
            assertRejected(400, "00260", call("POST", "", createBody(name = values[5], businessNo = digits.take(9))))
        }

        assertThat(logs).contains("/api/v1/admin/reservation/contract-targets", "-> 201", "-> 400")
        assertThat(logs).doesNotContain(values + listOf(digits, digits.standardHyphen(), digits.take(9), encode(values[4]), encode(values[0])))
    }

    private data class AuditRow(
        val action: String,
        val targetType: String?,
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
            AuditRow(it[AuditLogTable.action], it[AuditLogTable.targetType], it[AuditLogTable.targetId], it[AuditLogTable.detail].orEmpty())
        }
    }

    private fun JsonNode.leafTexts(): List<String> = when {
        isArray -> toList().flatMap { it.leafTexts() }
        isObject -> propertyNames().flatMap { path(it).leafTexts() }
        else -> listOf(asString())
    }

    /** 거절이면 "400", 받아들였으면 돌려준 항목 수 */
    private fun clampedOrRejected(response: HttpResponse<String>): String {
        val body = jsonMapper.readTree(response.body())
        if (response.statusCode() == 400 && body.text("code") == "00260") return "400"
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)

        return body.path("data").path("items").size().toString()
    }

    private fun created(
        name: String,
        businessNo: String? = null,
        address: String? = null,
        memo: String? = null,
        login: Map<String, String> = master,
    ): JsonNode {
        val response = call("POST", "", createBody(name, businessNo, address, memo), login)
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

    private fun idsOf(page: JsonNode): List<String> = page.path("items").toList().map { it.text("id") }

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

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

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

    private fun logIn(
        type: MemberType,
        permissions: Set<Permission> = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE),
        site: LoginSite = LoginSite.ADMIN,
    ): Map<String, String> = sessionRepository.logIn(MemberPrincipal(adminId, type, true, permissions, site))

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
        login: Map<String, String> = master,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/reservation/contract-targets$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** 블록을 실행하는 동안 앱이 남긴 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다 */
    private fun logsOf(block: () -> Unit): String {
        val lines = ConcurrentLinkedQueue<String>()
        val drained = CountDownLatch(1)
        val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
        val appender = object : AbstractAppender("계약대상로그검증", null, layout, false, emptyArray()) {
            override fun append(event: LogEvent) {
                if (event.message.formattedMessage == DRAIN_MARKER) drained.countDown()
                else lines += layout.toSerializable(event)
            }
        }
        val context = LogManager.getContext(false) as LoggerContext
        appender.start()
        context.configuration.rootLogger.addAppender(appender, null, null)
        Configurator.setLevel(APP_LOGGER, Level.DEBUG)

        try {
            block()
            LogManager.getLogger(APP_LOGGER).info(DRAIN_MARKER)
            assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            context.configuration.removeLogger(APP_LOGGER)
            context.configuration.rootLogger.removeAppender(appender.name)
            context.updateLoggers()
            appender.stop()
        }

        return lines.joinToString("")
    }

    private companion object {

        val FIELD_NAMES = setOf("name", "businessNo", "address", "memo", "status")
        const val APP_LOGGER = "com.media.bus"
        const val DRAIN_MARKER = "계약 대상 로그 수집 끝"
    }
}
