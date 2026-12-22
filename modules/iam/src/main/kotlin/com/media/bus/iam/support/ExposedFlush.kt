package com.media.bus.iam.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

private const val SQLSTATE_UNIQUE_VIOLATION = "23505"

private const val MEMBER_EMAIL_CONSTRAINT = "uq_member_email"

/** 쌓인 DAO 변경을 지금 DB로 내보내고 유니크 위반만 [onViolation]의 업무 예외로 바꾼다. 다른 DB 오류는 그대로 던진다 */
fun flushTranslatingUniqueViolation(onViolation: (ExposedSQLException) -> BusinessException) {
    try {
        TransactionManager.current().flushCache()
    } catch (e: ExposedSQLException) {
        if (e.sqlState != SQLSTATE_UNIQUE_VIOLATION) throw e
        throw onViolation(e)
    }
}

/** 중복 검사와 저장 사이에 같은 이메일이 먼저 저장됐으면 00251, 같은 아이디면 00250으로 알린다 */
fun flushNewMember() = flushTranslatingUniqueViolation { e ->
    BusinessException(
        if (e.message.orEmpty().contains(MEMBER_EMAIL_CONSTRAINT, ignoreCase = true)) {
            CommonResult.DUPLICATE_EMAIL_FAIL
        } else {
            CommonResult.DUPLICATE_USERNAME_FAIL
        },
    )
}
