package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.member.dto.MemberSearchCondition
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.repository.SellerTypePeriodRepository
import org.jetbrains.exposed.v1.core.eq
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 직원 판매자 유형(급여형·인센티브형) 적용 기간 서비스 */
@Service
class SellerTypeService(
    private val sellerTypePeriodRepository: SellerTypePeriodRepository,
    private val roleResolutionService: RoleResolutionService,
    private val memberRepository: MemberRepository,
    private val commissionPolicyQueryService: CommissionPolicyQueryService,
    private val salesCalendar: SalesCalendar,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 판매자 유형을 가질 수 있는 회원을 페이지로 읽고, 그 회원들의 기준일 유형·다음 기간·취소할 수 있는 기간을 한 번에 붙인다 */
    @Transactional(readOnly = true)
    fun findSellers(condition: SellerSearchCondition): PageResult<SellerListResponse> {
        val memberCondition = MemberSearchCondition(
            keyword = condition.keyword,
            status = SELLER_STATUS,
            page = condition.page.coerceAtLeast(0),
            size = condition.size.coerceIn(1, MAX_PAGE_SIZE),
        )
        val typeOn = condition.sellerType?.let { sellerTypePeriodRepository.memberTypeOn(condition.date, it) }
        val rows = memberRepository.searchByCondition(memberCondition, SELLER_ROLE_NAMES, typeOn)
        val totalCnt = memberRepository.countByCondition(memberCondition, SELLER_ROLE_NAMES, typeOn)

        val memberIds = rows.map { it.member.id.value }
        val current = commissionPolicyQueryService.sellerTypesOn(memberIds, condition.date)
        val periodsByMember = sellerTypePeriodRepository.findAllByMemberIds(memberIds)
        val items = rows.map { row ->
            val memberId = row.member.id.value
            val memberType = MemberType.fromName(row.roleName) ?: run {
                log.error("[SellerTypeService] 매핑 불가능한 역할 이름: {}", row.roleName)
                throw ServiceException(AuthResult.UNKNOWN_ROLE_NAME)
            }
            val periods = periodsByMember[memberId].orEmpty()
            val period = current[memberId]
            SellerListResponse(
                memberId = memberId,
                loginId = row.member.loginId,
                email = row.member.email,
                memberName = row.member.memberName,
                memberType = memberType,
                status = row.member.status,
                createdAt = row.member.createdAt,
                periodId = period?.periodId,
                sellerType = period?.sellerType,
                effectiveFrom = period?.effectiveFrom,
                effectiveTo = period?.effectiveTo,
                nextPeriod = periods.firstOrNull { it.effectiveFrom > condition.date }?.let(SellerTypePeriodResponse::from),
                cancellablePeriodId = periods.lastOrNull()?.takeIf { cancelRejection(it, periods) == null }?.id?.value,
            )
        }

        return PageResult(items = items, totalCnt = totalCnt, pageRows = memberCondition.size, pageNum = memberCondition.page)
    }

    /** 회원의 판매자 유형 기간을 최근 시작일 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findPeriods(memberId: UUID): List<SellerTypePeriodResponse> =
        sellerTypePeriodRepository.findAllByMemberId(memberId).reversed().map(SellerTypePeriodResponse::from)

    /** 회원 행을 잠그고 겹침을 검사한 뒤 새 기간을 넣는다. 열린 이전 기간은 새 시작일 전날로 끝내고 그 전후 값을 linked로 돌려준다 */
    @Transactional
    fun addPeriod(
        memberId: UUID,
        request: CreateSellerTypePeriodRequest,
        adminId: UUID,
    ): SellerTypePeriodChange {
        val effectiveTo = request.effectiveTo

        if (effectiveTo != null && effectiveTo < request.effectiveFrom) {
            throw BusinessException(AuthResult.INVALID_EFFECTIVE_PERIOD)
        }

        salesCalendar.requireOpen(request.effectiveFrom)
        val member = lockMember(memberId)
        val memberType = roleResolutionService.resolveTypesForMembers(listOf(memberId))[memberId]

        if (member.status != SELLER_STATUS || memberType !in SELLER_TYPES) {
            throw BusinessException(AuthResult.SELLER_NOT_ACTIVE_ADMIN)
        }

        val periods = sellerTypePeriodRepository.findAllByMemberId(memberId)

        if (periods.any { it.effectiveFrom >= request.effectiveFrom }) {
            throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_OVERLAP)
        }

        val previous = periods.lastOrNull()
        val previousTo = previous?.effectiveTo

        if (previousTo != null && previousTo >= request.effectiveFrom) {
            throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_OVERLAP)
        }

        val closed = previous?.takeIf { previousTo == null }
        val closedBefore = closed?.let(SellerTypePeriodResponse::from)
        closed?.closeBefore(request.effectiveFrom)
        val created = SellerTypePeriodEntity.create(
            memberId = memberId,
            sellerType = request.sellerType,
            effectiveFrom = request.effectiveFrom,
            effectiveTo = effectiveTo,
            closedPeriodId = closed?.id?.value,
            reason = request.reason,
            createdBy = adminId,
        )

        return SellerTypePeriodChange(
            period = SellerTypePeriodResponse.from(created),
            linked = closed?.let { Change(before = closedBefore, after = SellerTypePeriodResponse.from(it)) },
        )
    }

    /** 회원 행을 잠그고 마지막 기간을 취소한다. 그 기간이 자동으로 끝냈던 이전 기간은 종료일을 다시 비우고 그 전후 값을 linked로 돌려준다 */
    @Transactional
    fun cancelPeriod(memberId: UUID, periodId: UUID): SellerTypePeriodChange {
        lockMember(memberId)
        val periods = sellerTypePeriodRepository.findAllByMemberId(memberId)
        val target = periods.find { it.id.value == periodId } ?: throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_NOT_FOUND)
        cancelRejection(target, periods)?.let { throw BusinessException(it) }

        val cancelled = SellerTypePeriodResponse.from(target)
        val closed = target.closedPeriodId?.let { closedId -> periods.find { it.id.value == closedId } }
        val reopenedBefore = closed?.let(SellerTypePeriodResponse::from)
        closed?.reopen()
        target.delete()

        return SellerTypePeriodChange(
            period = cancelled,
            linked = closed?.let { Change(before = reopenedBefore, after = SellerTypePeriodResponse.from(it)) },
        )
    }

    /** 시작일 오름차순 기간 목록에서 target을 취소할 수 없는 까닭. 마지막 기간이고 시작일이 하한 이후면 null이다 */
    private fun cancelRejection(target: SellerTypePeriodEntity, periods: List<SellerTypePeriodEntity>): AuthResult? = when {
        target.id != periods.last().id -> AuthResult.SELLER_TYPE_PERIOD_NOT_LAST
        target.effectiveFrom < salesCalendar.earliestEffectiveFrom() -> AuthResult.SELLER_TYPE_PERIOD_IN_CLOSED_MONTH
        else -> null
    }

    private fun lockMember(memberId: UUID): MemberEntity =
        MemberEntity.find { MemberTable.id eq memberId }.forUpdate().firstOrNull()
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

    private companion object {

        val SELLER_STATUS = MemberStatus.ACTIVE
        val SELLER_TYPES = MemberType.entries.filter { it.isAdmin }
        val SELLER_ROLE_NAMES = SELLER_TYPES.map { it.name }.toSet()
        const val MAX_PAGE_SIZE = 100
    }
}
