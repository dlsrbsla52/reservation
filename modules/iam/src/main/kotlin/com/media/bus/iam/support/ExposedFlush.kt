package com.media.bus.iam.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult

private const val MEMBER_EMAIL_CONSTRAINT = "uq_member_email"

/** 중복 검사와 저장 사이에 같은 이메일이 먼저 저장됐으면 00251, 같은 아이디면 00250으로 알린다 */
fun flushNewMember() = flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { e ->
    BusinessException(
        if (e.message.orEmpty().contains(MEMBER_EMAIL_CONSTRAINT, ignoreCase = true)) {
            CommonResult.DUPLICATE_EMAIL_FAIL
        } else {
            CommonResult.DUPLICATE_USERNAME_FAIL
        },
    )
}
