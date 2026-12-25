package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.iam.admin.dto.ExistingSaleResponse
import com.media.bus.iam.admin.dto.ExistingSaleResult
import com.media.bus.iam.admin.dto.ExistingSaleRow
import com.media.bus.iam.admin.dto.ExistingSaleRowOutcome
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ExistingSaleAdminPort
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotRow
import com.media.bus.iam.port.dto.stop.GradeCandidateInfo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.*

/** 판매 목록에서 정류장을 찾아 계약으로 넣는 Facade. 감사 로그에는 건수만 남긴다 */
@Service
class AdminExistingSaleFacade(
    private val stopGradeAdminPort: StopGradeAdminPort,
    private val existingSaleAdminPort: ExistingSaleAdminPort,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 저장하지 않고 줄마다 넣을 수 있는지 요청 순서대로 돌려준다 */
    fun preview(rows: List<ExistingSaleRow>): ExistingSaleResponse = respond(rows, existingSaleAdminPort::preview)

    /** 넣을 수 있는 줄만 계약으로 넣고 줄 수, 넣은 수, 넣지 못한 수를 감사 로그에 남긴다. 도중에 실패해도 남긴다 */
    fun importAll(adminId: UUID, rows: List<ExistingSaleRow>): ExistingSaleResponse {
        val response = respond(rows, existingSaleAdminPort::importAll)
        auditLogService.adminAction(
            adminId,
            AuditAction.EXISTING_SALE_IMPORT,
            AuditTargetType.CONTRACT,
            null,
            "rowCount" to rows.size,
            "createdCount" to response.createdCount,
            "failedCount" to response.results.count { it.outcome == ExistingSaleRowOutcome.FAILED },
        )

        return response
    }

    private fun respond(rows: List<ExistingSaleRow>, save: (List<ExistingSaleSlotRow>) -> List<ExistingSaleSlotResult>): ExistingSaleResponse {
        val candidates = stopGradeAdminPort.findGradeCandidates(rows.mapNotNull { parseArsNo(it.arsNo) }.toSet())
        val today = LocalDate.now(SEOUL_ZONE)
        val placed = mutableSetOf<UUID>()
        val judgements = rows.map { judge(it, candidates, today, placed) }
        val slots = judgements.filterIsInstance<Judgement.Slot>()
        val saved = if (slots.isEmpty()) emptyList() else save(slots.map { it.row })

        if (saved.size != slots.size) {
            log.error("[AdminExistingSaleFacade] 넣은 결과 수가 보낸 줄 수와 다름: sent={}, received={}", slots.size, saved.size)
            throw ServiceException(CommonResult.ERROR)
        }

        val savedResults = saved.iterator()
        val results = rows.mapIndexed { index, row ->
            when (val judgement = judgements[index]) {
                is Judgement.Decided -> result(index, row, judgement.outcome, judgement.match, false)
                is Judgement.Slot -> savedResults.next().let { result(index, row, outcomeOf(it), judgement.match, it.hasActiveBooking) }
            }
        }

        return ExistingSaleResponse(
            readyCount = results.count { it.outcome == ExistingSaleRowOutcome.READY },
            createdCount = results.count { it.outcome == ExistingSaleRowOutcome.CREATED },
            results = results,
        )
    }

    /** 현재 등급표의 같은 코드 줄에서 이름으로 정류장 하나를 고른다. 같은 정류장이 앞 줄에서 이미 나왔으면 DUPLICATED다. 종료일이 지난 줄은 겹침에 넣지 않는다 */
    private fun judge(
        row: ExistingSaleRow,
        candidates: Map<String, List<GradeCandidateInfo>>,
        today: LocalDate,
        placed: MutableSet<UUID>,
    ): Judgement {
        val arsNo = parseArsNo(row.arsNo)
        val endDate = parseEndDate(row.endDate)
        if (arsNo == null || endDate == null) return Judgement.Decided(ExistingSaleRowOutcome.INVALID, null)

        val sameCode = candidates[arsNo].orEmpty()
        if (sameCode.isEmpty()) return Judgement.Decided(ExistingSaleRowOutcome.NOT_FOUND, null)

        val name = normalizeName(row.stopName.orEmpty())
        val sameName = sameCode.filter { normalizeName(it.stopName) == name }
        val match = when {
            sameName.size == 1 -> sameName.single()
            sameName.isEmpty() && sameCode.size == 1 -> sameCode.single()
            else -> return Judgement.Decided(ExistingSaleRowOutcome.AMBIGUOUS, null)
        }
        val stopId = match.stopId ?: return Judgement.Decided(ExistingSaleRowOutcome.NOT_REGISTERED, match)

        if (sameName.isEmpty() && row.confirmed != true) return Judgement.Decided(ExistingSaleRowOutcome.NAME_DIFFERENT, match)

        if (!endDate.isBefore(today) && !placed.add(stopId)) return Judgement.Decided(ExistingSaleRowOutcome.DUPLICATED, match)

        return Judgement.Slot(ExistingSaleSlotRow(stopId, normalizeName(match.stopName), endDate), match)
    }

    private fun outcomeOf(saved: ExistingSaleSlotResult): ExistingSaleRowOutcome =
        ExistingSaleRowOutcome.fromName(saved.outcome)?.takeIf { it in SAVED_OUTCOMES } ?: run {
            log.error("[AdminExistingSaleFacade] 알 수 없는 넣기 결과: stopId={}, outcome={}", saved.stopId, saved.outcome)
            throw ServiceException(CommonResult.ERROR)
        }

    private fun result(
        index: Int,
        row: ExistingSaleRow,
        outcome: ExistingSaleRowOutcome,
        match: GradeCandidateInfo?,
        hasActiveBooking: Boolean,
    ) = ExistingSaleResult(
        index = index,
        arsNo = row.arsNo,
        stopName = row.stopName,
        endDate = row.endDate,
        outcome = outcome,
        matchedStopName = match?.let { normalizeName(it.stopName) },
        standardStopId = match?.standardStopId,
        hasActiveBooking = hasActiveBooking,
    )

    /** 4자리는 앞에 0을 채워 5자리로 맞춘다. 그 밖의 값은 null이다 */
    private fun parseArsNo(value: String?): String? {
        val trimmed = value?.trim() ?: return null

        return when {
            FIVE_DIGITS.matches(trimmed) -> trimmed
            FOUR_DIGITS.matches(trimmed) -> "0$trimmed"
            else -> null
        }
    }

    private fun parseEndDate(value: String?): LocalDate? {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        return DATE_FORMATS.firstNotNullOfOrNull { parseDate(trimmed, it) }?.takeIf { it.year <= MAX_YEAR }
    }

    private fun parseDate(value: String, format: DateTimeFormatter): LocalDate? = try {
        LocalDate.parse(value, format)
    } catch (_: DateTimeParseException) {
        null
    }

    /** stop의 정류장 이름 정리와 같은 규칙이다. 줄바꿈을 모두 없애고 앞뒤 공백(전각 공백·NBSP 포함)을 뺀다 */
    private fun normalizeName(value: String): String = value.replace(LINE_BREAKS, "").trim()

    private sealed interface Judgement {

        val match: GradeCandidateInfo?

        data class Decided(
            val outcome: ExistingSaleRowOutcome,
            override val match: GradeCandidateInfo?,
        ) : Judgement

        data class Slot(
            val row: ExistingSaleSlotRow,
            override val match: GradeCandidateInfo,
        ) : Judgement
    }

    private companion object {

        const val MAX_YEAR = 9999
        val FIVE_DIGITS = Regex("[0-9]{5}")
        val FOUR_DIGITS = Regex("[0-9]{4}")
        val LINE_BREAKS = Regex("[\r\n]")
        val SAVED_OUTCOMES = setOf(
            ExistingSaleRowOutcome.READY,
            ExistingSaleRowOutcome.CREATED,
            ExistingSaleRowOutcome.ALREADY_SOLD,
            ExistingSaleRowOutcome.ENDED,
            ExistingSaleRowOutcome.FAILED,
        )
        val DATE_FORMATS = listOf("uuuu-MM-dd", "uuuu.MM.dd", "uu.MM.dd").map {
            DateTimeFormatter.ofPattern(it, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
        }
    }
}
