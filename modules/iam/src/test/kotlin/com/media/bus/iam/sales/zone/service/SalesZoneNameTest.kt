package com.media.bus.iam.sales.zone.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.zone.entity.SalesZoneEntity
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

@DisplayName("판매 구역 이름 검증")
class SalesZoneNameTest {

    private val salesZoneRepository = mockk<SalesZoneRepository>()
    private val service = SalesZoneService(salesZoneRepository, mockk<SalesAgencyRepository>(), mockk<RegionLookupPort>())

    @Test
    fun `줄바꿈 없는 공백만 있는 이름으로는 구역을 만들지 못한다`() {
        val thrown = catchThrowableOfType(BusinessException::class.java) {
            service.create("\u00A0", ZoneType.STAFF, null, UUID.randomUUID())
        }

        assertThat(thrown.result).isEqualTo(CommonResult.VALIDATION_FAIL)
    }

    @Test
    fun `줄바꿈 없는 공백만 있는 이름으로는 바꾸지 못한다`() {
        val zoneId = UUID.randomUUID()
        every { salesZoneRepository.findByIdForUpdate(zoneId) } returns mockk<SalesZoneEntity>()

        val thrown = catchThrowableOfType(BusinessException::class.java) {
            service.rename(zoneId, "\u00A0", UUID.randomUUID())
        }

        assertThat(thrown.result).isEqualTo(CommonResult.VALIDATION_FAIL)
    }
}
