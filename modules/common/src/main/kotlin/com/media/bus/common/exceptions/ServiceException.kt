package com.media.bus.common.exceptions

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult

/** 서비스 로직을 처리하는 중 예외가 발생할 경우 throw. 결과 코드가 선언한 상태와 상관없이 500이다. */
class ServiceException(
    result: Result = CommonResult.SERVICE_ERROR,
    cause: Throwable? = null,
) : BaseException(result, cause) {

    companion object {

        private const val serialVersionUID: Long = -6562069723570246584L
    }
}
