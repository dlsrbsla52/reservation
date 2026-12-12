package com.media.bus.iam.sales.service

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.dto.CreateSellerTypePeriodRequest
import com.media.bus.iam.sales.dto.SellerTypePeriodChange
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.repository.SellerTypePeriodRepository
import com.media.bus.iam.sales.salesCalendarOn
import org.assertj.core.api.Assertions.assertThat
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

    private fun serviceOn(today: LocalDate) =
        SellerTypeService(SellerTypePeriodRepository(), RoleResolutionService(MemberRoleRepository()), salesCalendarOn(today))

    private fun add(memberId: UUID, type: SellerType, from: LocalDate, effectiveTo: LocalDate? = null): SellerTypePeriodChange =
        database.tx { service.addPeriod(memberId, CreateSellerTypePeriodRequest(type, from, effectiveTo, null), adminId) }
}
