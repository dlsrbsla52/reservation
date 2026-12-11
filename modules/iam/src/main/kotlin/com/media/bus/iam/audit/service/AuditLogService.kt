package com.media.bus.iam.audit.service

import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.support.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.util.*

/** 감사 로그 기록 서비스. 저장에 실패해도 로그만 남기고, 부른 쪽의 작업은 실패시키지 않는다. */
@Service
class AuditLogService(
    private val auditLogWriter: AuditLogWriter,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 감사 이벤트를 기록한다. */
    fun record(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String? = null,
        targetId: String? = null,
        result: AuditResult = AuditResult.SUCCESS,
        detail: String? = null,
    ) {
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
                "[AuditLogService.record] 감사 로그 적재 실패. action={}, actorId={}, targetType={}, result={}",
                action, actorId, targetType, result, e,
            )
        }
    }

    /** 성공 이벤트 기록 — 가독성을 위한 헬퍼. */
    fun success(
        actorId: UUID?,
        actorType: AuditActorType,
        action: String,
        targetType: String? = null,
        targetId: String? = null,
        detail: String? = null,
    ) = record(actorId, actorType, action, targetType, targetId, AuditResult.SUCCESS, detail)

    /** 실패 이벤트 기록 — 로그인 실패, 비밀번호 불일치 등. */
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
