package com.media.bus.stop.support

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.stop.dto.external.PublicApiStop
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.entity.enums.StopType

/** 공공 API 원본 행을 저장할 값이나 거부 이유로 한 번만 가르는 순수 함수 모음 */
object PublicApiStopClassifier {

    private const val MAX_NAME_LENGTH = 50

    /** 한 페이지의 행을 받은 순서대로 가른다. 같은 `STOPS_NO`는 첫 유효 행만 받고 나머지는 거부한다. */
    fun classifyPage(rows: List<SeoulBusStopRow>): List<ClassifiedRow> {
        val acceptedStopIds = mutableSetOf<String>()

        return rows.map { row ->
            val classified = classify(row)

            if (classified is ClassifiedRow.Accepted && !acceptedStopIds.add(classified.stop.stopId)) {
                ClassifiedRow.Rejected(row.stopsNo, PublicApiRejectReason.DUPLICATED)
            } else {
                classified
            }
        }
    }

    /** 행 하나를 가른다. `NODE_ID`가 5자리 정류장 번호가 아니면 거부하지 않고 번호만 비운다. */
    fun classify(row: SeoulBusStopRow): ClassifiedRow {
        if (!StopIdentity.isStandardStopId(row.stopsNo)) return ClassifiedRow.Rejected(row.stopsNo, PublicApiRejectReason.INVALID_STOP_ID)

        val xCrd = Coordinate.parseOrNullLongitude(row.xCrd)
        val yCrd = Coordinate.parseOrNullLatitude(row.yCrd)
        if (xCrd == null || yCrd == null) return ClassifiedRow.Rejected(row.stopsNo, PublicApiRejectReason.INVALID_COORDINATE)

        val typeName = row.stopsType.trim()
        val stopsType = StopType.fromDisplayName(typeName)
            ?: return ClassifiedRow.Rejected(row.stopsNo, PublicApiRejectReason.UNKNOWN_STOP_TYPE, unknownType = typeName)

        if (row.stopsName.length > MAX_NAME_LENGTH) return ClassifiedRow.Rejected(row.stopsNo, PublicApiRejectReason.NAME_TOO_LONG)

        val nodeId = row.nodeId.trim()
        val arsNo = nodeId.takeIf(StopIdentity::isArsNo)

        return ClassifiedRow.Accepted(
            stop = PublicApiStop(row.stopsNo, row.stopsName, xCrd, yCrd, arsNo, stopsType),
            droppedNodeId = nodeId.takeIf { it.isNotEmpty() && arsNo == null },
        )
    }
}

/** 공공 API 원본 행을 가른 결과 */
sealed interface ClassifiedRow {

    /** 저장할 행. droppedNodeId는 정류장 번호 형식이 아니어서 비운 `NODE_ID`다 */
    data class Accepted(
        val stop: PublicApiStop,
        val droppedNodeId: String?,
    ) : ClassifiedRow

    /** 거부한 행. unknownType은 모르는 유형이라 거부했을 때만 앞뒤 공백을 뺀 원래 유형 값을 가진다 */
    data class Rejected(
        val stopsNo: String,
        val reason: PublicApiRejectReason,
        val unknownType: String? = null,
    ) : ClassifiedRow
}

/** 공공 API 행을 저장하지 않은 이유 */
enum class PublicApiRejectReason(
    override val displayName: String,
) : BaseEnum {
    INVALID_STOP_ID("표준 정류소 ID 형식이 다름"),
    INVALID_COORDINATE("좌표 불량"),
    UNKNOWN_STOP_TYPE("모르는 유형"),
    NAME_TOO_LONG("이름이 50자를 넘음"),
    DUPLICATED("한 페이지 안의 중복"),
    ;

    companion object {

        fun fromName(name: String): PublicApiRejectReason? = BaseEnum.fromName<PublicApiRejectReason>(name)
    }
}
