package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.dto.CreateSellerTypePeriodRequest
import com.media.bus.iam.sales.dto.SellerTypePeriodCancellation
import com.media.bus.iam.sales.dto.SellerTypePeriodChange
import com.media.bus.iam.sales.dto.SellerTypePeriodResponse
import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.repository.SellerTypePeriodRepository
import org.jetbrains.exposed.v1.core.eq
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 직원 판매자 유형(급여형·인센티브형) 적용 기간 서비스 */
@Service
class SellerTypeService(
    private val sellerTypePeriodRepository: SellerTypePeriodRepository,
    private val roleResolutionService: RoleResolutionService,
    private val salesCalendar: SalesCalendar,
) {

    /** 회원의 판매자 유형 기간을 최근 시작일 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findPeriods(memberId: UUID): List<SellerTypePeriodResponse> =
        sellerTypePeriodRepository.findAllByMemberId(memberId).reversed().map(SellerTypePeriodResponse::from)

    /** 회원 행을 잠그고 겹침을 검사한 뒤 새 기간을 넣는다. 열린 이전 기간은 새 시작일 전날로 끝낸다 */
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
        if (member.status != MemberStatus.ACTIVE || memberType?.isAdmin != true) {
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

        val previousBefore = previous?.let(SellerTypePeriodResponse::from)
        val closed = previous?.takeIf { previousTo == null }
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
            previous = previousBefore,
            closedPreviousTo = closed?.effectiveTo,
            created = SellerTypePeriodResponse.from(created),
        )
    }

    /** 회원 행을 잠그고 마지막 기간을 취소한다. 그 기간이 자동으로 끝냈던 이전 기간은 종료일을 다시 비운다 */
    @Transactional
    fun cancelPeriod(memberId: UUID, periodId: UUID): SellerTypePeriodCancellation {
        lockMember(memberId)
        val periods = sellerTypePeriodRepository.findAllByMemberId(memberId)
        val target = periods.find { it.id.value == periodId } ?: throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_NOT_FOUND)
        if (target.id != periods.last().id) {
            throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_NOT_LAST)
        }
        if (target.effectiveFrom < salesCalendar.earliestEffectiveFrom()) {
            throw BusinessException(AuthResult.SELLER_TYPE_PERIOD_IN_CLOSED_MONTH)
        }

        val cancelled = SellerTypePeriodResponse.from(target)
        val closed = target.closedPeriodId?.let { closedId -> periods.find { it.id.value == closedId } }
        val reopenedBefore = closed?.let(SellerTypePeriodResponse::from)
        closed?.reopen()
        target.delete()
        return SellerTypePeriodCancellation(
            cancelled = cancelled,
            reopenedBefore = reopenedBefore,
            reopened = closed?.let(SellerTypePeriodResponse::from),
        )
    }

    private fun lockMember(memberId: UUID): MemberEntity =
        MemberEntity.find { MemberTable.id eq memberId }.forUpdate().firstOrNull()
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)
}
