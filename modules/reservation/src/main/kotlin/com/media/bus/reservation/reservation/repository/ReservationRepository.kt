package com.media.bus.reservation.reservation.repository

import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.*

/** 예약 저장소 */
@Repository
class ReservationRepository(
    private val bookingLockRepository: BookingLockRepository,
) {

    @Transactional(readOnly = true)
    fun findById(id: UUID): ReservationEntity? = ReservationEntity.findById(id)

    /** 상태 전이용 조회. 같은 예약을 동시에 바꾸려는 요청을 순서대로 세운다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdForUpdate(id: UUID): ReservationEntity? =
        ReservationEntity.find { ReservationTable.id eq id }.forUpdate().firstOrNull()

    /** 본인 소유 예약만 잠금 조회. 다른 회원의 예약이면 null 을 반환하여 인가 검증에 사용한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdAndMemberIdForUpdate(id: UUID, memberId: UUID): ReservationEntity? =
        ReservationEntity.find {
            (ReservationTable.id eq id) and (ReservationTable.memberId eq memberId)
        }.forUpdate().firstOrNull()

    /** 회원의 예약 수. 페이지네이션 메타에 사용한다. */
    @Transactional(readOnly = true)
    fun countByMemberId(memberId: UUID): Long =
        ReservationTable.selectAll().where { ReservationTable.memberId eq memberId }.count()

    /** 회원의 예약 목록을 생성일 내림차순으로 페이지 조회한다. */
    @Transactional(readOnly = true)
    fun findByMemberIdPaged(memberId: UUID, window: PageWindow): List<ReservationEntity> =
        ReservationEntity.find { ReservationTable.memberId eq memberId }
            .orderBy(ReservationTable.createdAt to SortOrder.DESC, ReservationTable.id to SortOrder.DESC)
            .limit(window.size)
            .offset(window.offset)
            .toList()

    /** 같은 회원의 예약이 동시에 처리되지 않게 트랜잭션이 끝날 때까지 잠근다. 이미 처리 중이거나 잠금 행이 없으면 기다리지 않고 false를 돌려준다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun tryLockMember(memberId: UUID): Boolean = bookingLockRepository.tryLock(BookingLockKey.member(memberId))

    /** 회원이 [now]에 선점 중인 예약 수. 만료 시각이 지난 선점은 정리되기 전이라도 세지 않는다. 회원당 선점 한도 판정에 쓴다. */
    @Transactional(readOnly = true)
    fun countHoldingByMember(memberId: UUID, now: OffsetDateTime): Long =
        ReservationTable.selectAll()
            .where { (ReservationTable.memberId eq memberId) and isActiveHold(now) }
            .count()

    /** 회원 예약이 [now]에 만료 시각이 지난 선점이면 그 회원. 아니거나 파트너 부킹이면 null이다. 잠그지 않고, 뒤의 잠금 조회와 섞이지 않게 엔티티로 읽지 않는다 */
    @Transactional(readOnly = true)
    fun findMemberOfExpiredHold(id: UUID, now: OffsetDateTime): UUID? =
        ReservationTable.select(ReservationTable.memberId)
            .where { (ReservationTable.id eq id) and (ReservationTable.channel eq BookingChannel.MEMBER) and isExpiredHold(now) }
            .firstOrNull()
            ?.get(ReservationTable.memberId)

    /** 광고면을 현재 선점 중인 예약을 잠금 조회한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findHolderForUpdate(stopId: UUID, slotNo: Short): ReservationEntity? =
        ReservationEntity.find {
            (ReservationTable.stopId eq stopId) and
                (ReservationTable.slotNo eq slotNo) and
                (ReservationTable.status inList ReservationStatus.HOLDING)
        }.forUpdate().firstOrNull()

    /** 선점 기간이 지난 예약을 만료가 오래된 순으로 잠금 조회한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findExpiredHoldsForUpdate(now: OffsetDateTime, limit: Int): List<ReservationEntity> =
        ReservationEntity.find { isExpiredHold(now) }
            .orderBy(ReservationTable.holdExpiresAt to SortOrder.ASC)
            .limit(limit)
            .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED))
            .toList()

    /** 어드민용 회원 예약 목록을 조건으로 걸러 최신 생성순으로 페이지 조회한다. 파트너 부킹은 넣지 않는다. */
    @Transactional(readOnly = true)
    fun searchAdminReservations(condition: AdminReservationSearchCondition, window: PageWindow): List<ReservationEntity> =
        ReservationEntity.find { adminSearchPredicate(condition) }
            .orderBy(ReservationTable.createdAt to SortOrder.DESC, ReservationTable.id to SortOrder.DESC)
            .limit(window.size)
            .offset(window.offset)
            .toList()

    /** 어드민 검색 조건에 매칭되는 전체 예약 개수를 반환한다. 목록 쿼리와 같은 조건을 쓴다. */
    @Transactional(readOnly = true)
    fun countAdminReservations(condition: AdminReservationSearchCondition): Long =
        ReservationTable.selectAll().where { adminSearchPredicate(condition) }.count()

    private fun isExpiredHold(now: OffsetDateTime): Op<Boolean> =
        (ReservationTable.status inList ReservationStatus.HOLDING) and (ReservationTable.holdExpiresAt less now)

    private fun adminSearchPredicate(condition: AdminReservationSearchCondition): Op<Boolean> {
        val conditions = mutableListOf<Op<Boolean>>(ReservationTable.channel eq BookingChannel.MEMBER)
        condition.status?.let { conditions += ReservationTable.status eq it }
        condition.assigneeId?.let { conditions += ReservationTable.assigneeId eq it }
        condition.stopId?.let { conditions += ReservationTable.stopId eq it }
        condition.createdFrom?.let { conditions += ReservationTable.createdAt greaterEq it }
        condition.createdTo?.let { conditions += ReservationTable.createdAt lessEq it }

        return conditions.reduce { acc, op -> acc and op }
    }
}
