package com.media.bus.app.support

import com.media.bus.iam.port.StopConfirmLookupPort
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/** 확정 값 포트 자리에 들어가 등급별 단가만 테스트가 넣은 값으로 바꾸는 빈. 정류장 값과 정류장 예외 단가는 실제 어댑터가 준 값을 그대로 쓴다 */
class GradePriceStandIn(
    private val context: ApplicationContext,
) : StopConfirmLookupPort {

    private val prices = ConcurrentHashMap<String, Map<LocalDate, BigDecimal>>()

    private val actual: StopConfirmLookupPort by lazy {
        context.getBeansOfType(StopConfirmLookupPort::class.java).values.single { it !== this }
    }

    /** 등급별 단가 한 줄을 적용 시작일과 함께 더한다 */
    fun put(
        grade: String,
        effectiveFrom: LocalDate,
        monthlyPrice: Long,
    ) {
        prices.merge(grade, mapOf(effectiveFrom to BigDecimal.valueOf(monthlyPrice))) { old, added -> old + added }
    }

    /** 넣은 등급별 단가를 모두 지운다 */
    fun clear() = prices.clear()

    override fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo> =
        actual.findConfirmValues(stopIds, date).mapValues { (_, value) ->
            if (value.unitPriceSource == STOP) value else withGradePrice(value, date)
        }

    /** 정류장 예외 단가가 없으면 date에 적용되는 등급별 단가(시작일이 date 이하인 가장 늦은 줄)를 쓴다 */
    private fun withGradePrice(value: StopConfirmValueInfo, date: LocalDate): StopConfirmValueInfo {
        val price = value.grade
            ?.let { prices[it] }
            ?.filterKeys { !it.isAfter(date) }
            ?.maxByOrNull { it.key }
            ?.value

        return value.copy(unitPrice = price, unitPriceSource = price?.let { GRADE })
    }

    companion object {

        private const val STOP = "STOP"
        private const val GRADE = "GRADE"
    }
}

/** 등급별 단가가 필요한 부킹 확정 테스트의 설정. 확정 값 포트를 GradePriceStandIn으로 감싼다 */
@TestConfiguration
class GradePriceStandInConfig {

    @Bean
    @Primary
    fun gradePriceStandIn(context: ApplicationContext): GradePriceStandIn = GradePriceStandIn(context)
}
