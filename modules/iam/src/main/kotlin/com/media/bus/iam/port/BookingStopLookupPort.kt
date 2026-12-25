package com.media.bus.iam.port

import com.media.bus.iam.port.dto.stop.BookingStopInfo
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import java.time.LocalDate
import java.util.*

/** 부킹 기능이 쓰는 stop 모듈 포트. 정류장 값을 트랜잭션 밖에서 묶음으로 읽는다 */
interface BookingStopLookupPort {

    /** 부킹 목록과 상세에 붙일 정류장 값. 단가는 읽지 않는다. 없는 정류장은 맵에 없고 200곳을 넘으면 400이다 */
    fun findBookingStops(stopIds: Collection<UUID>): Map<UUID, BookingStopInfo>

    /** 관리 대상 정류장의 등급과 부킹 가능 여부. 관리 대상이 아니면 맵에 없다 */
    fun getManagedStopInfos(stopIds: Collection<UUID>): Map<UUID, ManagedStopInfo>

    /** 정류장마다 확정에 복사할 값. 단가는 [date]의 정류장 예외 단가, 없으면 [date]에 적용되는 등급별 단가다. 없는 정류장은 맵에 없다. */
    fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo>
}
