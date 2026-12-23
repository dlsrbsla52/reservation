package com.media.bus.reservation.contracttarget.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.validation.InputValidator
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.contracttarget.dto.ContractTargetChange
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import org.springframework.stereotype.Service
import java.util.*

/** 계약 대상 Facade. 이름·주소·메모의 공백과 사업자등록번호의 하이픈을 정리한 뒤에 검증한다 */
@Service
class ContractTargetFacade(
    private val contractTargetService: ContractTargetService,
) {

    /** 최근 등록순으로 찾는다. 쪽 번호는 0 이상, 쪽 크기는 1~100으로 맞춘다 */
    fun search(
        condition: ContractTargetSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetView> = contractTargetService.search(condition, page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE))

    /** 없으면 R0018 */
    fun find(id: UUID): ContractTargetView = contractTargetService.find(id)

    /** 이름이나 사업자등록번호가 같은 대상이 있어도 새로 만든다. 정리한 값이 형식에 맞지 않으면 400 */
    fun create(adminId: UUID, command: CreateContractTargetCommand): ContractTargetView {
        val cleaned = command.copy(name = cleanLine(command.name), address = cleanOptionalLine(command.address), memo = cleanMemo(command.memo))
        InputValidator.validate(cleaned)

        return contractTargetService.create(adminId, cleaned.copy(businessNo = normalizeBusinessNo(cleaned.businessNo)))
    }

    /** 정리한 값으로 바뀐 칸을 정한다. 없으면 R0018, 정리한 값이 형식에 맞지 않으면 400 */
    fun update(
        adminId: UUID,
        id: UUID,
        command: UpdateContractTargetCommand,
    ): ContractTargetChange {
        val cleaned = command.copy(name = cleanLine(command.name), address = cleanOptionalLine(command.address), memo = cleanMemo(command.memo))
        InputValidator.validate(cleaned)

        return contractTargetService.update(adminId, id, cleaned.copy(businessNo = normalizeBusinessNo(cleaned.businessNo)))
    }

    /** 줄바꿈(CR·LF)을 모두 없애고 앞뒤 공백(전각 공백·NBSP 포함)을 뺀다. 가운데 공백은 그대로 둔다 */
    private fun cleanLine(raw: String): String = raw.replace(LINE_BREAKS, "").trim()

    /** cleanLine으로 정리하고 비면 null */
    private fun cleanOptionalLine(raw: String?): String? = raw?.let(::cleanLine)?.ifEmpty { null }

    /** 앞뒤 공백(전각 공백·NBSP·줄바꿈 포함)만 빼고 비면 null */
    private fun cleanMemo(raw: String?): String? = raw?.trim()?.ifEmpty { null }

    /** 하이픈과 앞뒤 공백을 빼고, 비면 null, 숫자 10자리가 아니면 400 */
    private fun normalizeBusinessNo(raw: String?): String? {
        val digits = raw?.replace("-", "")?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        if (!BUSINESS_NO.matches(digits)) throw BusinessException(CommonResult.VALIDATION_FAIL)

        return digits
    }

    private companion object {

        const val MAX_PAGE_SIZE = 100

        val BUSINESS_NO = Regex("[0-9]{10}")

        val LINE_BREAKS = Regex("[\r\n]")
    }
}
