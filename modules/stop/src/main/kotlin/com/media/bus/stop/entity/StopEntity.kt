package com.media.bus.stop.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.support.Coordinate
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 정류소 Exposed DAO 엔티티 */
class StopEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, StopTable) {

    companion object : UUIDEntityClass<StopEntity>(StopTable) {

        /** 수동 등록 팩토리 -- 관리자가 단건 등록할 때 사용. */
        fun createFromRequest(request: SimpleStopCreateRequest, registeredById: UUID): StopEntity =
            new(UuidV7.generate()) {
                stopId = request.stopId
                stopName = request.stopName
                xCrd = Coordinate.parseLongitude(request.xCrd)
                yCrd = Coordinate.parseLatitude(request.yCrd)
                arsNo = request.arsNo
                stopsType = request.stopsType
                version = 0L
                this.registeredById = registeredById
                registeredBySource = ChangeSource.USER
                stopSource = StopSource.MANUAL
            }

        /** 노선정류소 파일 팩토리 -- 관리자가 올린 파일에서 DB에 없는 정류소를 등록할 때 사용. */
        fun createFromRouteFile(
            stopId: String,
            stopName: String,
            arsNo: String?,
            xCrd: BigDecimal,
            yCrd: BigDecimal,
            registeredById: UUID,
        ): StopEntity =
            new(UuidV7.generate()) {
                this.stopId = stopId
                this.stopName = stopName
                this.xCrd = xCrd
                this.yCrd = yCrd
                this.arsNo = arsNo
                stopsType = StopType.UNCLASSIFIED
                version = 0L
                this.registeredById = registeredById
                registeredBySource = ChangeSource.USER
                stopSource = StopSource.ROUTE_FILE
            }

        /** 공공 API 팩토리 -- 서울 열린데이터광장 데이터로 신규 등록할 때 사용. */
        fun createFromPublicApi(row: SeoulBusStopRow): StopEntity =
            new(UuidV7.generate()) {
                stopId = row.stopsNo
                stopName = row.stopsName
                xCrd = Coordinate.parseLongitude(row.xCrd)
                yCrd = Coordinate.parseLatitude(row.yCrd)
                arsNo = row.arsNoOrNull()
                stopsType = StopType.fromDisplayName(row.stopsType)
                version = 0L
                registeredById = null
                registeredBySource = ChangeSource.SYSTEM
                stopSource = StopSource.SEOUL_API
            }
    }

    var stopId by StopTable.stopId
    var stopName by StopTable.stopName
    var xCrd by StopTable.xCrd
    var yCrd by StopTable.yCrd
    var arsNo by StopTable.arsNo
    var stopsType by StopTable.stopsType
    var version by StopTable.version
    var registeredById by StopTable.registeredById
    var registeredBySource by StopTable.registeredBySource
    var stopSource by StopTable.stopSource

    /** 공공 API 데이터와 현재 엔티티를 비교해 변경이 있으면 필드를 갱신하고 히스토리 엔티티를 반환한다. */
    fun applyUpdate(row: SeoulBusStopRow, changeSource: ChangeSource): StopUpdateHistoryEntity? {
        val newType = StopType.fromDisplayName(row.stopsType)
        val newXCrd = Coordinate.parseLongitude(row.xCrd)
        val newYCrd = Coordinate.parseLatitude(row.yCrd)
        val newArsNo = row.arsNoOrNull()

        val changed = stopName != row.stopsName ||
            !Coordinate.isSame(xCrd, newXCrd) ||
            !Coordinate.isSame(yCrd, newYCrd) ||
            arsNo != newArsNo ||
            stopsType != newType

        if (!changed) return null

        val history = StopUpdateHistoryEntity.create(
            stop = this,
            newRow = row,
            newXCrd = newXCrd,
            newYCrd = newYCrd,
            newType = newType,
            changeSource = changeSource,
        )
        stopName = row.stopsName
        xCrd = newXCrd
        yCrd = newYCrd
        arsNo = newArsNo
        stopsType = newType
        updatedAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))

        return history
    }
}
