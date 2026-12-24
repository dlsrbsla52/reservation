package com.media.bus.iam.support

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import java.util.*

private val log = LoggerFactory.getLogger("com.media.bus.iam.support.CleanUpAfterCommit")

/** 업무를 커밋한 뒤의 저장소 정리를 실행한다. 저장소 장애면 ERROR만 남기고 업무는 성공으로 끝낸다 */
fun cleanUpAfterCommit(
    task: String,
    memberId: UUID,
    cleanUp: () -> Unit,
) {
    try {
        cleanUp()
    } catch (e: DataAccessException) {
        log.error("[cleanUpAfterCommit] 커밋 뒤 정리 실패. task={}, memberId={}", task, memberId, e)
    }
}
