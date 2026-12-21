package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 관리 대상 정류장 상태 */
enum class ManagedStopStatus(
    override val displayName: String,
) : BaseEnum {
    ACTIVE("관리 중"),
    INACTIVE("관리 안 함"),
    ;

    companion object {

        fun fromName(name: String): ManagedStopStatus? = BaseEnum.fromName<ManagedStopStatus>(name)
    }
}
