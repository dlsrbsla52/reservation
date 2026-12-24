package com.media.bus.iam.port

import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotRow

/** 기존 판매분 넣기가 쓰는 reservation 모듈 포트 */
interface ExistingSaleAdminPort {

    /** 저장하지 않고 결과만 돌려준다. 결과는 요청 순서이고 빈 입력이면 빈 목록. */
    fun preview(rows: List<ExistingSaleSlotRow>): List<ExistingSaleSlotResult>

    /** 넣을 수 있는 줄만 계약으로 넣는다. 도중에 실패하면 던지지 않고 그 줄부터 끝까지 FAILED로 준다. 결과는 요청 순서이고 빈 입력이면 빈 목록. */
    fun importAll(rows: List<ExistingSaleSlotRow>): List<ExistingSaleSlotResult>
}
