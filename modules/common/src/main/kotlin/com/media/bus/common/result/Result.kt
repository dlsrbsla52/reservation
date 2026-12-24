package com.media.bus.common.result

import org.springframework.http.HttpStatus
import java.io.Serializable

/**
 * ## 작업 결과 인터페이스
 *
 * 모든 Result enum이 구현해야 하는 공통 계약.
 */
interface Result : Serializable {

    val code: String

    val message: String

    /**
     * 이 Result 코드에 대응하는 HTTP 상태 코드.
     *
     * 기본값은 400 Bad Request이며, 각 구현체(enum)가 의미에 맞게 오버라이드한다.
     * `BusinessException`만 이 값을 응답 상태로 쓴다. 인증(401)·권한(403)·서비스(500) 예외는
     * 이 값과 상관없이 예외 종류가 상태를 정한다(`BaseException.httpStatus`).
     */
    fun httpStatus(): HttpStatus = HttpStatus.BAD_REQUEST
}
