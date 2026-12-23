package com.media.bus.reservation.booking.repository

import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.ReservationHistoryEntity
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹과 현황판 조회 저장소 */
@Repository
class PartnerBookingRepository {

    /** 파트너 부킹 검색 조건. 신청 일시는 [createdFrom] 이상 [createdBefore] 미만이다. [confirmGroupId]는 지금 그 그룹인 확정만, [endedBefore]가 있으면 확정 그룹의 종료일이 그날보다 앞인 확정만 */
    data class Filter(
        val agencyId: UUID? = null,
        val status: ReservationStatus? = null,
        val bookingGroupId: UUID? = null,
        val keyword: String? = null,
        val createdFrom: OffsetDateTime? = null,
        val createdBefore: OffsetDateTime? = null,
        val confirmGroupId: UUID? = null,
        val endedBefore: LocalDate? = null,
    )

    /** 파트너 부킹만 찾는다. 회원 예약이면 null이다 */
    @Transactional(readOnly = true)
    fun findById(id: UUID): ReservationEntity? =
        ReservationEntity.find { (ReservationTable.id eq id) and isPartner() }.firstOrNull()

    /** 상태를 바꾸기 전에 파트너 부킹 행을 잠근다. 회원 예약이면 null이다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdForUpdate(id: UUID): ReservationEntity? =
        ReservationEntity.find { (ReservationTable.id eq id) and isPartner() }.forUpdate().firstOrNull()

    @Transactional(readOnly = true)
    fun findByIds(ids: Collection<UUID>): List<ReservationEntity> =
        if (ids.isEmpty()) emptyList() else ReservationEntity.find { (ReservationTable.id inList ids) and isPartner() }.toList()

    /** 정류장을 지금 잡고 있는 예약·부킹. 만료 시각이 지난 것은 빼고 만료 없는 것은 넣는다 */
    @Transactional(readOnly = true)
    fun findActiveHolders(
        stopIds: Collection<UUID>,
        slotNo: Short,
        now: OffsetDateTime,
    ): List<ReservationEntity> =
        ReservationEntity.find { (ReservationTable.stopId inList stopIds) and (ReservationTable.slotNo eq slotNo) and isActive(now) }
            .toList()

    /** 회사가 지금 쓰는 부킹 수. 만료 시각이 지난 것은 세지 않고 만료 없는 것은 센다 */
    @Transactional(readOnly = true)
    fun countActiveByAgency(agencyId: UUID, now: OffsetDateTime): Long =
        ReservationTable.selectAll()
            .where { isPartner() and (ReservationTable.agencyId eq agencyId) and isActive(now) }
            .count()

    /** 현황판. 지금 잡혀 있는 회원 예약과 파트너 부킹을 최신순으로 */
    @Transactional(readOnly = true)
    fun findBoard(
        keyword: String?,
        now: OffsetDateTime,
        page: Int,
        size: Int,
    ): List<ReservationEntity> = page(boardPredicate(keyword, now), page, size)

    @Transactional(readOnly = true)
    fun countBoard(keyword: String?, now: OffsetDateTime): Long =
        ReservationTable.selectAll().where { boardPredicate(keyword, now) }.count()

    /** 파트너 부킹을 조건으로 걸러 최신순으로 */
    @Transactional(readOnly = true)
    fun search(
        filter: Filter,
        page: Int,
        size: Int,
    ): List<ReservationEntity> = page(searchPredicate(filter), page, size)

    @Transactional(readOnly = true)
    fun count(filter: Filter): Long = ReservationTable.selectAll().where { searchPredicate(filter) }.count()

    /** 회사의 그 직원이 신청한 부킹 가운데 담당자 셋이 모두 있는 가장 최근 것 */
    @Transactional(readOnly = true)
    fun findLatestWithContact(agencyId: UUID, requesterId: UUID): ReservationEntity? =
        ReservationEntity.find {
            isPartner() and
                (ReservationTable.agencyId eq agencyId) and
                (ReservationTable.memberId eq requesterId) and
                ReservationTable.contactName.isNotNull() and
                ReservationTable.contactPhone.isNotNull() and
                ReservationTable.contactEmail.isNotNull()
        }
            .orderBy(ReservationTable.createdAt to SortOrder.DESC, ReservationTable.id to SortOrder.DESC)
            .limit(1)
            .firstOrNull()

    /** 부킹 이력을 쌓인 순서로 */
    @Transactional(readOnly = true)
    fun findHistory(reservationId: UUID): List<ReservationHistoryEntity> =
        ReservationHistoryEntity.find { ReservationHistoryTable.reservationId eq reservationId }
            .orderBy(ReservationHistoryTable.createdAt to SortOrder.ASC, ReservationHistoryTable.id to SortOrder.ASC)
            .toList()

    /** 부킹마다 마지막 승인·반려·가부킹 취소·확정 되돌리기의 사유 */
    @Transactional(readOnly = true)
    fun findDecisionReasons(reservationIds: Collection<UUID>): Map<UUID, String?> {
        if (reservationIds.isEmpty()) return emptyMap()

        return ReservationHistoryTable.selectAll()
            .where { (ReservationHistoryTable.reservationId inList reservationIds) and (ReservationHistoryTable.action inList DECISIONS) }
            .orderBy(ReservationHistoryTable.createdAt to SortOrder.ASC, ReservationHistoryTable.id to SortOrder.ASC)
            .associate { it[ReservationHistoryTable.reservationId].value to it[ReservationHistoryTable.reason] }
    }

    private fun page(
        predicate: Op<Boolean>,
        page: Int,
        size: Int,
    ): List<ReservationEntity> =
        ReservationEntity.find { predicate }
            .orderBy(ReservationTable.createdAt to SortOrder.DESC, ReservationTable.id to SortOrder.DESC)
            .limit(size)
            .offset(start = page.toLong() * size)
            .toList()

    private fun isPartner(): Op<Boolean> = ReservationTable.channel eq BookingChannel.PARTNER

    /** 진행 중이고 만료 시각이 지나지 않았다. 만료 일시가 없으면 만료되지 않은 것이다 */
    private fun isActive(now: OffsetDateTime): Op<Boolean> =
        (ReservationTable.status inList ReservationStatus.HOLDING) and
            (ReservationTable.holdExpiresAt.isNull() or (ReservationTable.holdExpiresAt greaterEq now))

    private fun boardPredicate(keyword: String?, now: OffsetDateTime): Op<Boolean> =
        listOfNotNull(isActive(now), keywordPredicate(keyword)).reduce { acc, op -> acc and op }

    private fun searchPredicate(filter: Filter): Op<Boolean> {
        val conditions = mutableListOf(isPartner())
        filter.agencyId?.let { conditions += ReservationTable.agencyId eq it }
        filter.status?.let { conditions += ReservationTable.status eq it }
        filter.bookingGroupId?.let { conditions += ReservationTable.bookingGroupId eq it }
        keywordPredicate(filter.keyword)?.let { conditions += it }
        filter.createdFrom?.let { conditions += ReservationTable.createdAt greaterEq it }
        filter.createdBefore?.let { conditions += ReservationTable.createdAt less it }
        filter.confirmGroupId?.let {
            conditions +=
                (ReservationTable.status eq ReservationStatus.CONFIRMED) and (ReservationTable.confirmGroupId eq it)
        }
        filter.endedBefore?.let { conditions += endedBefore(it) }

        return conditions.reduce { acc, op -> acc and op }
    }

    private fun endedBefore(date: LocalDate): Op<Boolean> =
        (ReservationTable.status eq ReservationStatus.CONFIRMED) and
            (
                ReservationTable.confirmGroupId inSubQuery
                    BookingConfirmGroupTable.select(BookingConfirmGroupTable.id).where { BookingConfirmGroupTable.contractEndDate less date }
                )

    /** 정류장 이름의 일부나 정류장 번호로 찾는다 */
    private fun keywordPredicate(keyword: String?): Op<Boolean>? {
        val word = keyword?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val pattern = LikePattern("%", '\\') + LikePattern.ofLiteral(word) + LikePattern("%", '\\')

        return (ReservationTable.stopName like pattern) or (ReservationTable.arsNo eq word)
    }

    private companion object {

        val DECISIONS = listOf(BookingAction.APPROVED, BookingAction.REJECTED, BookingAction.APPROVAL_CANCELLED, BookingAction.CONFIRM_REVERTED)
    }
}
