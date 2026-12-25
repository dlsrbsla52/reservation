package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.service.StopRegisterService
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus

/** 공공 API가 정류소를 모자라게 줘 멈춘 일괄 등록이 관리자에게 S0031(409)로 전달되는지 확인한다 */
@DisplayName("IamStopAdminAdapter — 모자란 공공 API 응답")
class IamStopBulkRegisterIncompleteSpecTest {

    private val stopRegisterService = mockk<StopRegisterService>()
    private val adapter = IamStopAdminAdapter(mockk(), mockk(), mockk(), stopRegisterService, mockk())

    @Test
    fun `일괄 등록의 S0031은 같은 예외 그대로 409로 전달한다`() {
        val incomplete = BusinessException(StopResult.SEOUL_API_INCOMPLETE)
        every { stopRegisterService.registerAllFromPublicApi() } throws incomplete

        val thrown = assertThrows<BusinessException> { adapter.registerBulk() }

        assertThat(thrown).isSameAs(incomplete)
        assertThat(thrown.result.code).isEqualTo("S0031")
        assertThat(thrown.httpStatus).isEqualTo(HttpStatus.CONFLICT)
    }
}
