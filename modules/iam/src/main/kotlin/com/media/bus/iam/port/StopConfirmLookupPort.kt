package com.media.bus.iam.port

import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import java.time.LocalDate
import java.util.*

/** 부킹 확정이 쓰는 stop 모듈 포트. 확정 직전에 트랜잭션 밖에서 정류장 값을 묶음으로 읽는다 */
interface StopConfirmLookupPort {

    /** 정류장마다 확정에 복사할 값. 단가는 [date]의 정류장 예외 단가, 없으면 [date]에 적용되는 등급별 단가다. 없는 정류장은 맵에 없다. */
    fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo>
}
