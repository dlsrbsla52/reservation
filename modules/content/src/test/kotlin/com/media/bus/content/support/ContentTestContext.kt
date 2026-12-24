package com.media.bus.content.support

import com.media.bus.content.guard.InquiryRateLimiter
import com.media.bus.content.service.ContentImageService
import com.media.bus.content.service.FaqService
import com.media.bus.content.service.InquiryService
import com.media.bus.content.service.NoticeService
import com.media.bus.content.service.NoticeWriter
import com.media.bus.content.service.PortfolioService
import com.media.bus.content.service.PortfolioWriter
import com.media.bus.content.storage.ContentStorage
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.spring7.transaction.ExposedSpringTransactionAttributeSource
import org.jetbrains.exposed.v1.spring7.transaction.SpringTransactionManager
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.util.function.Supplier
import javax.sql.DataSource

/** 콘텐츠 서비스를 운영처럼 Spring 트랜잭션 프록시(요청마다 따로 커밋, 재시도 없음)로 띄우는 설정 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
@ComponentScan(basePackages = ["com.media.bus.content.repository"])
@Import(
    ContentImageService::class,
    PortfolioWriter::class,
    PortfolioService::class,
    NoticeWriter::class,
    NoticeService::class,
    FaqService::class,
    InquiryService::class,
)
class ContentTestConfig {

    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager =
        SpringTransactionManager(dataSource, DatabaseConfig { defaultMaxAttempts = 1 })

    @Bean
    @Primary
    fun exposedTransactionAttributeSource() = ExposedSpringTransactionAttributeSource()
}

/** 콘텐츠 서비스를 띄운다. 저장소는 테스트가 스텁을 넣은 목이고, 문의 호출 제한은 넘기지 않으면 스텁 없는 목이다 */
fun contentTestContext(
    dataSource: DataSource,
    storage: ContentStorage,
    rateLimiter: InquiryRateLimiter = mockk(),
): AnnotationConfigApplicationContext = AnnotationConfigApplicationContext().apply {
    registerBean(DataSource::class.java, Supplier<DataSource> { dataSource })
    registerBean(ContentStorage::class.java, Supplier<ContentStorage> { storage })
    registerBean(InquiryRateLimiter::class.java, Supplier<InquiryRateLimiter> { rateLimiter })
    register(ContentTestConfig::class.java)
    refresh()
}
