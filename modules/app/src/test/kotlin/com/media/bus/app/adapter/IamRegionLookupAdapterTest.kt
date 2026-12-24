package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.region.dto.RegionResponse
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.service.RegionService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus

/** iam 지역 조회 → stop 어댑터 계약 테스트 */
@DisplayName("IamRegionLookupAdapter")
class IamRegionLookupAdapterTest {

    private val regionService = mockk<RegionService>()
    private val adapter = IamRegionLookupAdapter(regionService)

    @Test
    fun `지역 목록은 단계 문자열을 enum으로 바꿔 넘기고 단계는 이름 문자열로 옮긴다`() {
        every { regionService.findAll(RegionLevel.SIGUNGU, "11") } returns
            listOf(RegionResponse("11110", "종로구", RegionLevel.SIGUNGU, "11", true))
        every { regionService.findAll(null, null) } returns listOf(RegionResponse("11", "서울특별시", RegionLevel.SIDO, null, true))

        val seoul = adapter.getRegions("SIGUNGU", "11").single()
        val all = adapter.getRegions(" ", null).single()

        assertThat(listOf(seoul.code, seoul.name, seoul.level, seoul.parentCode)).containsExactly("11110", "종로구", "SIGUNGU", "11")
        assertThat(seoul.active).isTrue()
        assertThat(all.level to all.parentCode).isEqualTo("SIDO" to null)
    }

    @Test
    fun `알 수 없는 지역 단계는 제공자를 부르지 않고 400 으로 거절한다`() {
        val error = assertThrows<BusinessException> { adapter.getRegions("DONG", null) }

        assertThat(error.result to error.httpStatus).isEqualTo(CommonResult.VALIDATION_FAIL to HttpStatus.BAD_REQUEST)
        verify(exactly = 0) { regionService.findAll(any(), any()) }
    }

    @Test
    fun `지역 코드 묶음 조회는 사용 안 함 여부를 옮기고 빈 묶음은 제공자를 부르지 않는다`() {
        every { regionService.findByCodes(listOf("11990")) } returns listOf(RegionResponse("11990", "폐지구", RegionLevel.SIGUNGU, "11", false))

        assertThat(adapter.getRegionsByCodes(listOf("11990")).single().active).isFalse()
        assertThat(adapter.getRegionsByCodes(emptyList())).isEmpty()
        verify(exactly = 1) { regionService.findByCodes(any()) }
    }
}
