package com.media.bus.iam.audit.service

import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.support.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.util.*

/** 감사 로그 기록 서비스. 서비스의 트랜잭션이 끝난 뒤(Facade)에 부른다. 저장에 실패해도 로그만 남기고, 부른 쪽의 작업은 실패시키지 않는다. */
@Service
class AuditLogService(
    private val auditLogWriter: AuditLogWriter,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 감사 이벤트를 자기 트랜잭션으로 기록한다. 트랜잭션 안에서 부르면 원래 작업에 끼어들지 않도록 기록하지 않고 ERROR를 남긴다. */
    fun record(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String? = null,
        targetId: String? = null,
        result: AuditResult = AuditResult.SUCCESS,
        detail: String? = null,
    ) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            log.error(
                "[AuditLogService.record] 트랜잭션 안에서 감사 기록을 요청해 남기지 않음. 서비스가 끝난 뒤(Facade)에서 부른다. action={}, actorId={}",
                action,
                actorId,
                IllegalStateException(),
            )

            return
        }

        try {
            val request = currentRequest()
            auditLogWriter.write(
                actorId = actorId,
                actorType = actorType,
                action = action,
                targetType = targetType,
                targetId = targetId,
                ip = ClientIpResolver.resolve(request),
                userAgent = request?.getHeader("User-Agent")?.take(500),
                result = result,
                detail = detail,
            )
        } catch (e: Exception) {
            log.error(
                "[AuditLogService.record] 감사 로그 적재 실패. action={}, actorId={}, targetType={}, targetId={}, result={}",
                action,
                actorId,
                targetType,
                targetId,
                result,
                e,
            )
        }
    }

    /** 성공 이벤트를 기록한다. */
    fun success(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String? = null,
        targetId: String? = null,
        detail: String? = null,
    ) = record(actorId, actorType, action, targetType, targetId, AuditResult.SUCCESS, detail)

    /** 관리자가 한 일을 기록한다. */
    fun adminAction(
        adminId: UUID,
        action: String,
        targetType: String,
        targetId: Any?,
        vararg detail: Pair<String, Any?>,
    ) =
        success(
            actorId = adminId,
            actorType = AuditActorType.ADMIN,
            action = action,
            targetType = targetType,
            targetId = targetId?.toString(),
            detail = auditDetail(*detail).takeIf { detail.isNotEmpty() },
        )

    /** 관리자가 바꾼 값을 변경 전후와 함께 기록한다. 실제로 바뀐 것이 없으면 기록하지 않는다. */
    fun adminChange(
        adminId: UUID,
        action: String,
        targetType: String,
        targetId: UUID,
        before: Map<String, String?>,
        after: Map<String, String?>,
    ) {
        if (before == after) return
        adminAction(adminId, action, targetType, targetId, "before" to before, "after" to after)
    }

    /** 실패 이벤트를 기록한다. */
    fun failure(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String? = null,
        targetId: String? = null,
        detail: String? = null,
    ) = record(actorId, actorType, action, targetType, targetId, AuditResult.FAILURE, detail)

    private fun currentRequest(): HttpServletRequest? =
        (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
}
