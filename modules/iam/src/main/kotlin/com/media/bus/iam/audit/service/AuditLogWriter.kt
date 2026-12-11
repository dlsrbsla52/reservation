package com.media.bus.iam.audit.service

import com.media.bus.iam.audit.entity.AuditLogEntity
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 감사 로그를 별도 트랜잭션으로 저장하는 빈. 저장 실패는 커밋할 때 드러나므로 [AuditLogService]가 밖에서 받아 처리한다. */
@Component
class AuditLogWriter {

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun write(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String?,
        targetId: String?,
        ip: String?,
        userAgent: String?,
        result: AuditResult,
        detail: String?,
    ) {
        AuditLogEntity.create(actorId, actorType, action, targetType, targetId, ip, userAgent, result, detail)
    }
}
