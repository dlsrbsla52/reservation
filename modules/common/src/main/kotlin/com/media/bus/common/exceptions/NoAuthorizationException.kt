package com.media.bus.common.exceptions

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import org.springframework.http.HttpStatus

/** 해당 기능 또는 자원에 권한이 없을 경우 throw. 결과 코드가 선언한 상태와 상관없이 403이다. */
class NoAuthorizationException(
    result: Result = CommonResult.AUTHORIZATION_FAIL,
    cause: Throwable? = null,
) : BaseException(result, cause) {

    override val httpStatus: HttpStatus
        get() = HttpStatus.FORBIDDEN

    companion object {

        private const val serialVersionUID: Long = 2119428331469523918L
    }
}
