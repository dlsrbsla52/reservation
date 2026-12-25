package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.entity.MemberStatusHistoryEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.time.Instant
import java.time.OffsetDateTime
import java.util.*

/** 정지와 해제를 실제 요청으로 한 뒤 회원 상태 변경 이력 조회의 순서와 값과 권한을 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("회원 상태 변경 이력 조회")
class MemberStatusHistoryApiTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `정지와 해제의 이력을 최신순으로 이전 상태와 이후 상태와 사유와 바꾼 관리자와 함께 준다`() {
        val first = api.admin()
        val second = api.admin()
        val target = api.saveMember(MemberType.MEMBER)
        val other = api.saveMember(MemberType.MEMBER)
        change("suspend", target, first, "첫 정지")
        change("suspend", other, first, "다른 회원 정지")
        change("unsuspend", target, second, "정지 해제")
        change("suspend", target, first, "두 번째 정지")

        val response = history(target.id, second)

        api.assertSuccess(response)
        val rows = rowsOf(response)
        assertThat(rows.map { it.change }).containsExactly(
            Change("ACTIVE", "SUSPENDED", "두 번째 정지", first.member.id),
            Change("SUSPENDED", "ACTIVE", "정지 해제", second.member.id),
            Change("ACTIVE", "SUSPENDED", "첫 정지", first.member.id),
        )
        assertThat(rows.associate { it.id to it.createdAt }).isEqualTo(savedTimes(target))
        assertThat(rows.map { it.createdAt }).isSortedAccordingTo(reverseOrder<Instant>()).doesNotHaveDuplicates()
    }

    @Test
    fun `상태를 바꾼 적이 없는 회원은 빈 목록이고 없는 회원은 404 A0010이다`() {
        val admin = api.admin()

        val unchanged = history(api.saveMember(MemberType.MEMBER).id, admin)

        api.assertSuccess(unchanged)
        assertThat(rowsOf(unchanged)).isEmpty()
        api.assertRejected(history(UUID.randomUUID(), admin), 404, "A0010")
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["ADMIN_USER", "ADMIN_DEVELOPER"])
    fun `최고 관리자가 아닌 관리자는 모든 권한이 있어도 403 00230이다`(type: MemberType) {
        val target = api.saveMember(MemberType.MEMBER)

        api.assertRejected(history(target.id, api.admin(type)), 403, "00230")
    }

    private fun history(memberId: UUID, requester: LoggedIn): HttpResponse<String> =
        api.send("GET", "/admin/members/$memberId/status-history", requester.headers)

    /** 상태를 바꾸는 요청을 보내고, 다음 변경과 시각이 겹치지 않게 지금까지의 이력을 한 시간씩 앞당긴다 */
    private fun change(
        action: String,
        target: SavedMember,
        requester: LoggedIn,
        reason: String,
    ) {
        api.assertSuccess(api.send("PUT", "/admin/members/${target.id}/$action", requester.headers, """{"reason":"$reason"}"""))
        api.inTransaction { savedHistory(target).forEach { it.createdAt = it.createdAt.minusHours(1) } }
    }

    private fun savedTimes(target: SavedMember): Map<UUID, Instant> =
        api.inTransaction { savedHistory(target).associate { it.id.value to it.createdAt.toInstant() } }

    private fun savedHistory(target: SavedMember): List<MemberStatusHistoryEntity> =
        MemberStatusHistoryEntity.find { MemberStatusHistoryTable.memberId eq target.id }.toList()

    private fun rowsOf(response: HttpResponse<String>): List<HistoryRow> = api.data(response).toList().map {
        HistoryRow(
            id = UUID.fromString(it.path("id").asString()),
            change = Change(
                it.path("previousStatus").asString(),
                it.path("newStatus").asString(),
                it.path("reason").asString(),
                UUID.fromString(it.path("changedBy").asString()),
            ),
            createdAt = OffsetDateTime.parse(it.path("createdAt").asString()).toInstant(),
        )
    }

    /** 응답의 이력 한 줄 */
    private data class HistoryRow(
        val id: UUID,
        val change: Change,
        val createdAt: Instant,
    )

    /** 이력이 담은 변경 내용 */
    private data class Change(
        val before: String,
        val after: String,
        val reason: String,
        val changedBy: UUID,
    )
}
