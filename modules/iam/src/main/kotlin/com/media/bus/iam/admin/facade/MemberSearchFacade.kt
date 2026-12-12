package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.iam.admin.dto.MemberSearchResponse
import com.media.bus.iam.admin.service.MemberSearchService
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.member.dto.MemberSearchCondition
import org.springframework.stereotype.Service
import java.util.*

/** 관리자 회원 조건 검색 Facade. 검색어는 개인정보이므로 조건의 이름과 건수만 검색이 끝난 뒤 감사 로그에 남긴다. */
@Service
class MemberSearchFacade(
    private val memberSearchService: MemberSearchService,
    private val auditLogService: AuditLogService,
) {

    fun search(
        requesterId: UUID,
        condition: MemberSearchCondition,
        allowedCategories: Set<MemberCategory>,
    ): PageResult<MemberSearchResponse> = memberSearchService.search(condition, allowedCategories).also {
        auditLogService.adminAction(
            requesterId,
            AuditAction.MEMBER_SEARCH,
            AuditTargetType.MEMBER,
            null,
            "conditions" to condition.usedNames(),
            "count" to it.items.size,
        )
    }
}
