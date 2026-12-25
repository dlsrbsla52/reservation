package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

/** 제공 모듈이 던진 예외를 HTTP 상태 기준으로 그대로 넘기거나 바꾸는지 확인한다 */
@DisplayName("제공 모듈 호출의 예외 변환")
class ProviderCallsSpecTest {

    private fun thrownBy(error: Exception): Throwable? = catchThrowable { callProvider<Unit> { throw error } }

    @Test
    fun `업무·인증·권한 예외는 같은 객체를 그대로 던진다`() {
        listOf(
            BusinessException(CommonResult.VALIDATION_FAIL),
            BusinessException(CommonResult.USER_NOT_FOUND_FAIL),
            BusinessException(CommonResult.DUPLICATE_EMAIL_FAIL),
            NoAuthenticationException(),
            NoAuthorizationException(),
        ).forEach { assertThat(thrownBy(it)).isSameAs(it) }
    }

    @Test
    fun `서비스 예외는 원인을 유지한 채 공통 오류 코드의 500으로 바꾼다`() {
        val error = ServiceException(CommonResult.SERVICE_ERROR)

        val thrown = thrownBy(error)

        assertThat(thrown).isInstanceOfSatisfying(ServiceException::class.java) {
            assertThat(it.result).isEqualTo(CommonResult.ERROR)
            assertThat(it.httpStatus).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
            assertThat(it.cause).isSameAs(error)
        }
    }

    @Test
    fun `동시 처리 한도를 넘은 예외는 원인을 유지한 채 429로 바꾼다`() {
        val error = BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("spec"))

        val thrown = thrownBy(error)

        assertThat(thrown).isInstanceOfSatisfying(BusinessException::class.java) {
            assertThat(it.result).isEqualTo(CommonResult.BULKHEAD_FULL)
            assertThat(it.httpStatus).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
            assertThat(it.cause).isSameAs(error)
        }
    }

    @Test
    fun `그 밖의 예외는 같은 객체가 그대로 나간다`() {
        val error = IllegalStateException("other")

        assertThat(thrownBy(error)).isSameAs(error)
    }
}
