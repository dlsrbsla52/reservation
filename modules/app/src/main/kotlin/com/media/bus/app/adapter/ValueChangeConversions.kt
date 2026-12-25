package com.media.bus.app.adapter

import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.reservation.support.ValueChange

/** reservation이 돌려준 변경 전후 값을 iam 포트 값으로 옮긴다. 계약, 예약, 부킹 관리 어댑터가 함께 쓴다 */
internal fun ValueChange.toAdminValueChange() = AdminValueChange(before = before, after = after)
