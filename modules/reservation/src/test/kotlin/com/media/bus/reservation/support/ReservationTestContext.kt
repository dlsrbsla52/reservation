package com.media.bus.reservation.support

import com.media.bus.reservation.contract.port.MemberLookupPort
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.port.StopLookupPort
import io.mockk.mockk
import org.jetbrains.exposed.v1.spring7.transaction.ExposedSpringTransactionAttributeSource
import org.jetbrains.exposed.v1.spring7.transaction.SpringTransactionManager
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.Primary
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.util.function.Supplier
import javax.sql.DataSource

/** 예약 모듈의 서비스와 저장소만 띄우는 테스트 설정. 컨트롤러·스케줄러·Redis 게이트는 뺀다 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
@ComponentScan(
    basePackages = ["com.media.bus.reservation"],
    excludeFilters = [
        ComponentScan.Filter(
            type = FilterType.REGEX,
            pattern = [".*Controller", ".*Scheduler", ".*HoldConfig", ".*StopHoldGate"],
        ),
    ],
)
class ReservationTestConfig {

    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager = SpringTransactionManager(dataSource)

    @Bean
    @Primary
    fun exposedTransactionAttributeSource() = ExposedSpringTransactionAttributeSource()
}

/** Spring 트랜잭션으로 예약 모듈을 띄운다. 운영과 같이 실패한 트랜잭션을 다시 실행하지 않는다 */
fun reservationTestContext(
    dataSource: DataSource,
    stopLookupPort: StopLookupPort,
    stopHoldGate: StopHoldGate,
    holdProperties: HoldProperties = HoldProperties(),
): AnnotationConfigApplicationContext = AnnotationConfigApplicationContext().apply {
    registerBean(DataSource::class.java, Supplier<DataSource> { dataSource })
    registerBean(StopLookupPort::class.java, Supplier<StopLookupPort> { stopLookupPort })
    registerBean(MemberLookupPort::class.java, Supplier<MemberLookupPort> { mockk<MemberLookupPort>() })
    registerBean(StopHoldGate::class.java, Supplier<StopHoldGate> { stopHoldGate })
    registerBean(HoldProperties::class.java, Supplier<HoldProperties> { holdProperties })
    register(ReservationTestConfig::class.java)
    refresh()
}
