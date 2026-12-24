package com.media.bus.common.exceptions

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/**
 * ## Root Exception
 *
 * 메시지는 항상 `Result.message`에서 온다. 예외에 문자열을 직접 넘기는 생성자는 두지 않는다.
 * 하위 클래스는 `result`·`cause`를 전달하고, 500이 아니면 `httpStatus`를 재정의한다.
 */
abstract class BaseException(
    val result: Result,
    cause: Throwable? = null,
) : RuntimeException(cause) {

    /** 이 예외가 응답으로 나갈 때의 HTTP 상태. `ExceptionAdvisor`가 로그 수준도 이 값으로 정한다. */
    open val httpStatus: HttpStatus
        get() = HttpStatus.INTERNAL_SERVER_ERROR

    final override val message: String
        get() = result.message
}
