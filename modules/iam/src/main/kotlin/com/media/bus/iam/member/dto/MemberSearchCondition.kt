package com.media.bus.iam.member.dto

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import java.time.OffsetDateTime

/** 회원 조건 검색 파라미터 */
data class MemberSearchCondition(
    val keyword: String? = null,

    val status: MemberStatus? = null,

    val type: MemberType? = null,

    val businessNumber: String? = null,

    val createdFrom: OffsetDateTime? = null,

    val createdTo: OffsetDateTime? = null,

    val page: Int = 0,

    val size: Int = 20,
) {

    /** 값을 지정한 검색 조건의 이름. 값은 개인정보일 수 있어 감사 로그에는 이름만 남긴다. */
    fun usedNames(): List<String> = listOfNotNull(
        "keyword".takeUnless { keyword.isNullOrBlank() },
        "status".takeIf { status != null },
        "type".takeIf { type != null },
        "businessNumber".takeUnless { businessNumber.isNullOrBlank() },
        "createdFrom".takeIf { createdFrom != null },
        "createdTo".takeIf { createdTo != null },
    )
}
