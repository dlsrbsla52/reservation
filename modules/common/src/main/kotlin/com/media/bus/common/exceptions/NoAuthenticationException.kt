package com.media.bus.common.exceptions

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import org.springframework.http.HttpStatus

/** 인증에 실패할 경우 throw. 결과 코드가 선언한 상태와 상관없이 401이다. */
class NoAuthenticationException(
    result: Result = CommonResult.AUTHENTICATION_FAIL,
    cause: Throwable? = null,
) : BaseException(result, cause) {

    override val httpStatus: HttpStatus
        get() = HttpStatus.UNAUTHORIZED

    companion object {

        private const val serialVersionUID: Long = 6940889666952870454L
    }
}
