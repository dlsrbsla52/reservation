package com.media.bus.iam.admin.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.dto.MemberSearchResponse
import com.media.bus.iam.member.dto.MemberSearchCondition
import com.media.bus.iam.member.repository.MemberRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 회원 조건 검색 공용 서비스 */
@Service
class MemberSearchService(
    private val memberRepository: MemberRepository,
) {

    /** 허용 카테고리 범위 내에서 조건에 맞는 회원을 페이지 조회한다. */
    @Transactional(readOnly = true)
    fun search(rawCondition: MemberSearchCondition, allowedCategories: Set<MemberCategory>): PageResult<MemberSearchResponse> {
        val window = PageWindow.of(rawCondition.page, rawCondition.size)
        val condition = rawCondition.copy(page = window.page, size = window.size)

        val roleNames = MemberType.entries
            .filter { it.category in allowedCategories }
            .filter { condition.type == null || it == condition.type }
            .map { it.name }
            .toSet()

        if (roleNames.isEmpty()) {
            return PageResult(emptyList(), 0, condition.size, condition.page)
        }

        val rows = memberRepository.searchByCondition(condition, roleNames)
        val totalCnt = memberRepository.countByCondition(condition, roleNames)

        return PageResult(
            items = rows.map { MemberSearchResponse.of(it.member, it.memberType()) },
            totalCnt = totalCnt,
            pageRows = condition.size,
            pageNum = condition.page,
        )
    }
}
