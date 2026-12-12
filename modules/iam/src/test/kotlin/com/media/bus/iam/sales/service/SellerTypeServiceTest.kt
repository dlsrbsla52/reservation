package com.media.bus.iam.sales.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.salesCalendarOn
import com.media.bus.iam.sales.sellerTypeService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.*

class SellerTypeServiceTest {

    private val database = SalesTestDatabase()
    private val today = LocalDate.of(2030, 3, 15)
    private val monthStart = LocalDate.of(2030, 3, 1)
    private val service = serviceOn(today)
    private val adminId = UUID.randomUUID()

    @Test
    fun `새 기간을 넣으면 끝나지 않은 이전 기간을 새 시작일 전날로 끝낸다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        add(member, SellerType.INCENTIVE, today.plusDays(1))

        val change = add(member, SellerType.SALARIED, today.plusDays(10))

        assertThat(change.linked?.before?.effectiveTo).isNull()
        assertThat(change.linked?.after?.effectiveTo).isEqualTo(today.plusDays(9))
        assertThat(change.linked?.after?.id).isEqualTo(change.linked?.before?.id)
        val periods = database.tx { service.findPeriods(member) }
        assertThat(periods.map { Triple(it.sellerType, it.effectiveFrom, it.effectiveTo) }).containsExactly(
            Triple(SellerType.SALARIED, today.plusDays(10), null),
            Triple(SellerType.INCENTIVE, today.plusDays(1), today.plusDays(9)),
        )
    }

    @Test
    fun `마지막 기간의 시작일과 같거나 앞선 시작일은 겹침으로 거절한다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        add(member, SellerType.INCENTIVE, today.plusDays(5))

        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_OVERLAP) { add(member, SellerType.SALARIED, today.plusDays(5)) }
        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_OVERLAP) { add(member, SellerType.SALARIED, today.plusDays(3)) }
        assertThat(database.tx { service.findPeriods(member) }.single().effectiveTo).isNull()
    }

    @Test
    fun `종료일이 있는 이전 기간과 겹치면 거절하고 그 뒤에서 시작하면 이전 기간을 건드리지 않는다`() {
        val member = database.saveMember(MemberType.ADMIN_DEVELOPER)
        add(member, SellerType.INCENTIVE, today.plusDays(1), effectiveTo = today.plusDays(10))

        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_OVERLAP) { add(member, SellerType.SALARIED, today.plusDays(10)) }
        val change = add(member, SellerType.SALARIED, today.plusDays(11))

        assertThat(change.linked).isNull()
        assertThat(database.tx { service.findPeriods(member) }.map { it.effectiveTo }).containsExactly(null, today.plusDays(10))
    }

    @Test
    fun `관리자가 아닌 회원은 거절한다`() {
        val member = database.saveMember(MemberType.MEMBER)

        database.assertRejected(AuthResult.SELLER_NOT_ACTIVE_ADMIN) { add(member, SellerType.INCENTIVE, today.plusDays(1)) }
    }

    @Test
    fun `활성 상태가 아닌 관리자는 거절한다`() {
        val member = database.saveMember(MemberType.ADMIN_USER, MemberStatus.SUSPENDED)

        database.assertRejected(AuthResult.SELLER_NOT_ACTIVE_ADMIN) { add(member, SellerType.INCENTIVE, today.plusDays(1)) }
    }

    @Test
    fun `없는 회원은 거절한다`() {
        database.assertRejected(AuthResult.MEMBER_NOT_FOUND) { add(UUID.randomUUID(), SellerType.INCENTIVE, today.plusDays(1)) }
    }

    @Test
    fun `지난달 말일 시작은 거절하고 이번 달 1일 시작은 받으며 시작일보다 앞선 종료일은 거절한다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)

        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) { add(member, SellerType.INCENTIVE, monthStart.minusDays(1)) }
        database.assertRejected(AuthResult.INVALID_EFFECTIVE_PERIOD) {
            add(member, SellerType.INCENTIVE, today.plusDays(3), effectiveTo = today.plusDays(2))
        }
        assertThat(add(member, SellerType.INCENTIVE, monthStart).period.effectiveFrom).isEqualTo(monthStart)
    }

    @Test
    fun `마지막 기간을 취소하면 그 기간이 자동으로 끝낸 이전 기간의 종료일을 다시 비우고 같은 시작일로 다시 넣을 수 있다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        val first = add(member, SellerType.INCENTIVE, monthStart).period
        val second = add(member, SellerType.SALARIED, today.plusDays(10)).period

        val cancellation = database.tx { service.cancelPeriod(member, second.id) }

        assertThat(cancellation.period.id).isEqualTo(second.id)
        assertThat(cancellation.linked?.before?.effectiveTo).isEqualTo(today.plusDays(9))
        assertThat(cancellation.linked?.after?.id to cancellation.linked?.after?.effectiveTo).isEqualTo(first.id to null)
        assertThat(database.tx { service.findPeriods(member) }.map { it.id to it.effectiveTo }).containsExactly(first.id to null)
        assertThat(add(member, SellerType.SALARIED, today.plusDays(10)).linked?.after?.effectiveTo).isEqualTo(today.plusDays(9))
    }

    @Test
    fun `직접 종료일을 넣은 이전 기간은 취소해도 건드리지 않는다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        add(member, SellerType.INCENTIVE, today, effectiveTo = today.plusDays(5))
        val second = add(member, SellerType.SALARIED, today.plusDays(10)).period

        val cancellation = database.tx { service.cancelPeriod(member, second.id) }

        assertThat(cancellation.linked).isNull()
        assertThat(database.tx { service.findPeriods(member) }.map { it.effectiveTo }).containsExactly(today.plusDays(5))
    }

    @Test
    fun `마지막이 아닌 기간과 다른 회원의 기간과 없는 회원은 취소하지 않는다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        val other = database.saveMember(MemberType.ADMIN_USER)
        val first = add(member, SellerType.INCENTIVE, today).period
        add(member, SellerType.SALARIED, today.plusDays(10))
        val otherPeriod = add(other, SellerType.INCENTIVE, today).period

        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_NOT_LAST) { service.cancelPeriod(member, first.id) }
        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_NOT_FOUND) { service.cancelPeriod(member, otherPeriod.id) }
        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_NOT_FOUND) { service.cancelPeriod(member, UUID.randomUUID()) }
        database.assertRejected(AuthResult.MEMBER_NOT_FOUND) { service.cancelPeriod(UUID.randomUUID(), first.id) }
        assertThat(database.tx { service.findPeriods(member) }).hasSize(2)
    }

    @Test
    fun `이번 달 1일 전에 시작한 기간은 취소하지 않고 이번 달 1일에 시작한 기간은 취소한다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        val february = serviceOn(LocalDate.of(2030, 2, 10))
        val lastMonth = database.tx {
            february.addPeriod(member, CreateSellerTypePeriodRequest(SellerType.INCENTIVE, LocalDate.of(2030, 2, 20), null, null), adminId)
        }.period

        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_IN_CLOSED_MONTH) { service.cancelPeriod(member, lastMonth.id) }
        val thisMonth = add(member, SellerType.SALARIED, monthStart).period
        database.tx { service.cancelPeriod(member, thisMonth.id) }

        assertThat(database.tx { service.findPeriods(member) }.map { it.id to it.effectiveTo }).containsExactly(lastMonth.id to null)
    }

    @Test
    fun `판매자 목록은 활성 관리자만 기준일 유형과 함께 돌려준다`() {
        val incentive = database.saveMember(MemberType.ADMIN_USER)
        val none = database.saveMember(MemberType.ADMIN_MASTER)
        val salaried = database.saveMember(MemberType.ADMIN_DEVELOPER)
        database.saveMember(MemberType.MEMBER)
        database.saveMember(MemberType.BUSINESS)
        database.saveMember(MemberType.ADMIN_USER, MemberStatus.SUSPENDED)
        database.saveMember(MemberType.ADMIN_USER, MemberStatus.INACTIVE)
        val period = add(incentive, SellerType.INCENTIVE, monthStart, effectiveTo = today.plusDays(3)).period
        add(salaried, SellerType.SALARIED, today)

        val page = sellers(today)
        val rows = page.items.associateBy { it.memberId }

        assertThat(rows.keys).containsExactlyInAnyOrder(incentive, none, salaried)
        assertThat(page.totalCnt).isEqualTo(3)
        val row = rows.getValue(incentive)
        assertThat(listOf(row.periodId, row.sellerType, row.effectiveFrom, row.effectiveTo))
            .containsExactly(period.id, SellerType.INCENTIVE, monthStart, today.plusDays(3))
        assertThat(row.memberType to row.status).isEqualTo(MemberType.ADMIN_USER to MemberStatus.ACTIVE)
        assertThat(row.loginId).startsWith("u_")
        assertThat(
            rows.getValue(salaried).sellerType to rows.getValue(salaried).memberType,
        ).isEqualTo(SellerType.SALARIED to MemberType.ADMIN_DEVELOPER)
        val empty = rows.getValue(none)
        assertThat(listOf(empty.periodId, empty.sellerType, empty.effectiveFrom, empty.effectiveTo, empty.nextPeriod, empty.cancellablePeriodId))
            .containsOnlyNulls()
    }

    @Test
    fun `기준일의 유형과 기준일 뒤에 시작하는 가장 가까운 기간을 준다`() {
        val member = database.saveMember(MemberType.ADMIN_USER)
        val first = add(member, SellerType.INCENTIVE, today.plusDays(1)).period
        val second = add(member, SellerType.SALARIED, today.plusDays(10)).period

        val before = sellers(today).items.single()
        val during = sellers(today.plusDays(9)).items.single()
        val after = sellers(today.plusDays(10)).items.single()

        assertThat(before.periodId to before.nextPeriod?.id).isEqualTo(null to first.id)
        assertThat(during.periodId to during.effectiveTo).isEqualTo(first.id to today.plusDays(9))
        assertThat(during.nextPeriod?.id to during.nextPeriod?.sellerType).isEqualTo(second.id to SellerType.SALARIED)
        assertThat(after.periodId to after.nextPeriod).isEqualTo(second.id to null)
        assertThat(listOf(before, during, after).map { it.cancellablePeriodId }).containsOnly(second.id)
    }

    @Test
    fun `유형 조건은 기준일에 그 유형인 회원만 주고 NONE은 기준일에 기간이 없는 회원만 준다`() {
        val incentive = database.saveMember(MemberType.ADMIN_USER)
        val salaried = database.saveMember(MemberType.ADMIN_USER)
        val ended = database.saveMember(MemberType.ADMIN_USER)
        val future = database.saveMember(MemberType.ADMIN_USER)
        val none = database.saveMember(MemberType.ADMIN_USER)
        add(incentive, SellerType.INCENTIVE, today)
        add(salaried, SellerType.SALARIED, today)
        add(ended, SellerType.INCENTIVE, monthStart, effectiveTo = today.minusDays(1))
        add(future, SellerType.SALARIED, today.plusDays(1))

        fun ids(date: LocalDate, filter: SellerTypeFilter) = sellers(date, filter).items.map { it.memberId }

        assertThat(ids(today, SellerTypeFilter.INCENTIVE)).containsExactly(incentive)
        assertThat(ids(today, SellerTypeFilter.SALARIED)).containsExactly(salaried)
        assertThat(ids(today, SellerTypeFilter.NONE)).containsExactlyInAnyOrder(ended, future, none)
        assertThat(sellers(today, SellerTypeFilter.NONE).totalCnt).isEqualTo(3)
        assertThat(ids(today.minusDays(1), SellerTypeFilter.INCENTIVE)).containsExactly(ended)
        assertThat(ids(today.plusDays(1), SellerTypeFilter.SALARIED)).containsExactlyInAnyOrder(salaried, future)
    }

    @Test
    fun `취소할 수 있는 기간은 취소와 같은 판정으로 시작일이 이번 달 1일 이후인 마지막 기간이다`() {
        val february = serviceOn(LocalDate.of(2030, 2, 10))
        fun addInFebruary(memberId: UUID) = database.tx {
            february.addPeriod(memberId, CreateSellerTypePeriodRequest(SellerType.INCENTIVE, LocalDate.of(2030, 2, 20), null, null), adminId)
        }.period
        val closedOnly = database.saveMember(MemberType.ADMIN_USER)
        val closedPeriod = addInFebruary(closedOnly)
        val reopenable = database.saveMember(MemberType.ADMIN_USER)
        addInFebruary(reopenable)
        val thisMonth = add(reopenable, SellerType.SALARIED, monthStart).period
        val open = database.saveMember(MemberType.ADMIN_USER)
        add(open, SellerType.INCENTIVE, today.plusDays(1))
        val openLast = add(open, SellerType.SALARIED, today.plusDays(5)).period
        val empty = database.saveMember(MemberType.ADMIN_USER)

        val cancellable = sellers(today).items.associate { it.memberId to it.cancellablePeriodId }

        assertThat(cancellable).containsExactlyInAnyOrderEntriesOf(
            mapOf(closedOnly to null, reopenable to thisMonth.id, open to openLast.id, empty to null),
        )
        database.assertRejected(AuthResult.SELLER_TYPE_PERIOD_IN_CLOSED_MONTH) { service.cancelPeriod(closedOnly, closedPeriod.id) }
        cancellable.mapNotNull { (memberId, periodId) -> periodId?.let { memberId to it } }
            .forEach { (memberId, periodId) ->
                assertThat(database.tx { service.cancelPeriod(memberId, periodId) }.period.id).isEqualTo(periodId)
            }
    }

    @Test
    fun `페이지 크기를 1에서 100 사이로 맞추고 전체 건수와 함께 겹치지 않게 나눠 준다`() {
        val members = (1..3).map { database.saveMember(MemberType.ADMIN_USER) }

        val first = sellers(today, page = 0, size = 2)
        val second = sellers(today, page = 1, size = 2)
        val clamped = sellers(today, page = -1, size = 0)

        assertThat(first.items.size to second.items.size).isEqualTo(2 to 1)
        assertThat(listOf(first.totalCnt, second.totalCnt, clamped.totalCnt)).containsOnly(3L)
        assertThat((first.items + second.items).map { it.memberId }).containsExactlyInAnyOrderElementsOf(members)
        assertThat(Triple(clamped.pageNum, clamped.pageRows, clamped.items.size)).isEqualTo(Triple(0, 1, 1))
        assertThat(sellers(today, size = 1000).pageRows).isEqualTo(100)
    }

    @Test
    fun `검색어는 관리자 회원 검색과 같이 아이디와 이메일과 이름의 부분 일치로 거른다`() {
        val kim = database.saveMember(MemberType.ADMIN_USER, name = "김판매")
        database.saveMember(MemberType.ADMIN_USER, name = "이판매")

        assertThat(sellers(today, keyword = "김판").items.map { it.memberId }).containsExactly(kim)
        assertThat(sellers(today, keyword = "판매").totalCnt).isEqualTo(2)
        assertThat(sellers(today, keyword = "없는이름").items).isEmpty()
    }

    @Test
    fun `회원 수와 상관없이 기간 테이블은 두 번만 읽는다`() {
        repeat(5) {
            val member = database.saveMember(MemberType.ADMIN_USER)
            add(member, SellerType.INCENTIVE, today)
            add(member, SellerType.SALARIED, today.plusDays(3))
        }
        val statements = mutableListOf<String>()

        val page = database.tx {
            TransactionManager.current().addLogger(
                object : SqlLogger {
                    override fun log(context: StatementContext, transaction: Transaction) {
                        statements += context.sql(transaction)
                    }
                },
            )
            service.findSellers(SellerSearchCondition(today, null, null, 0, 20))
        }

        assertThat(page.items).hasSize(5).allMatch { it.sellerType == SellerType.INCENTIVE && it.nextPeriod != null }
        assertThat(statements.filter { it.contains("seller_type_period", ignoreCase = true) }).hasSize(2)
    }

    private fun serviceOn(today: LocalDate) = sellerTypeService(salesCalendarOn(today))

    private fun sellers(
        date: LocalDate,
        filter: SellerTypeFilter? = null,
        keyword: String? = null,
        page: Int = 0,
        size: Int = 20,
    ): PageResult<SellerListResponse> = database.tx { service.findSellers(SellerSearchCondition(date, filter, keyword, page, size)) }

    private fun add(
        memberId: UUID,
        type: SellerType,
        from: LocalDate,
        effectiveTo: LocalDate? = null,
    ): SellerTypePeriodChange =
        database.tx { service.addPeriod(memberId, CreateSellerTypePeriodRequest(type, from, effectiveTo, null), adminId) }
}
