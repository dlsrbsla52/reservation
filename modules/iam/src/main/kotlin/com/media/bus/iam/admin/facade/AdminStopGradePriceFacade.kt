package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.dto.CreateGradePriceRequest
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.stop.GradePrice
import org.springframework.stereotype.Service
import java.util.*

/** 등급별 단가 관리 Facade. 등록과 삭제는 stop 저장이 끝난 뒤 트랜잭션 밖에서 감사 로그 한 줄을 남긴다 */
@Service
class AdminStopGradePriceFacade(
    private val stopGradeAdminPort: StopGradeAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun getGradePrices(): List<GradePrice> = TODO()

    /** 등급별 단가를 등록하고 STOP_GRADE_PRICE_CREATE를 남긴다 */
    fun createGradePrice(adminId: UUID, request: CreateGradePriceRequest): GradePrice = TODO()

    /** 등급별 단가를 지우고 STOP_GRADE_PRICE_DELETE를 남긴다 */
    fun deleteGradePrice(adminId: UUID, id: UUID): Unit = TODO()
}
