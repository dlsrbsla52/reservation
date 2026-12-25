package com.media.bus.app.configuration

import com.media.bus.app.security.CorsProperties
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.reservation.reservation.hold.HoldProperties
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.ClassPathResource
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration

/** 잘못된 설정이면 시작이 멈추고 저장소의 설정 파일은 서로 맞는지 확인한다 */
@DisplayName("시작 설정 검증")
class StartupSettingSpecTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CorsProperties::class, HoldProperties::class)
    class PropertiesConfig

    @Nested
    @DisplayName("설정 바인딩")
    inner class Binding {

        @ParameterizedTest
        @ValueSource(strings = ["", " ", "   "])
        fun `일반 origin이 비었거나 공백이면 시작이 실패한다`(origin: String) = assertStartupFails("cors.allowed-origin" to origin)

        @ParameterizedTest
        @ValueSource(strings = ["", " "])
        fun `관리자 origin은 비어도 시작한다`(origin: String) = start("cors.admin-allowed-origin" to origin) {
            assertThat(it.startupFailure).isNull()
            assertThat(it.getBean(CorsProperties::class.java).allowedOrigin).isEqualTo(ORIGIN)
        }

        @ParameterizedTest
        @ValueSource(strings = ["0", "-1"])
        fun `만료 처리 묶음 크기가 0 이하면 시작이 실패한다`(size: String) = assertStartupFails("reservation.hold.expiry-batch-size" to size)

        @Test
        fun `선점 기간에 단위가 없으면 시작이 실패한다`() = assertStartupFails("reservation.hold.duration" to "7")

        @ParameterizedTest
        @ValueSource(strings = ["0", "0s"])
        fun `게이트 유지 시간이 0이면 시작이 실패한다`(ttl: String) = assertStartupFails("reservation.hold.gate-ttl" to ttl)

        @ParameterizedTest
        @ValueSource(strings = ["0", "0s"])
        fun `점유 캐시 유지 시간이 0이면 시작이 실패한다`(ttl: String) = assertStartupFails("reservation.hold.occupied-cache-ttl" to ttl)

        @Test
        fun `설정 파일의 선점 값이면 시작한다`() {
            val hold = base.textMap("reservation.hold").mapKeys { (name, _) -> "reservation.hold.$name" }

            start(*hold.toList().toTypedArray()) {
                assertThat(it.startupFailure).isNull()
                val properties = it.getBean(HoldProperties::class.java)
                assertThat(properties.duration).isEqualTo(Duration.ofDays(7))
                assertThat(properties.gateTtl).isEqualTo(Duration.ofSeconds(5))
                assertThat(properties.occupiedCacheTtl).isEqualTo(Duration.ofSeconds(30))
                assertThat(properties.expiryBatchSize).isEqualTo(100)
            }
        }

        private fun assertStartupFails(setting: Pair<String, String>) {
            start { assertThat(it.startupFailure).describedAs("바꾸기 전 설정").isNull() }
            start(setting) { assertThat(it.startupFailure).describedAs("%s", setting).isNotNull() }
        }

        /** 공백이 잘리지 않게 값을 그대로 넣고, 기본 설정에서 [changes]만 바꿔 띄운다. */
        private fun start(vararg changes: Pair<String, String>, verify: (AssertableApplicationContext) -> Unit) {
            val settings: Map<String, Any> = VALID_SETTINGS + changes

            ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration::class.java))
                .withUserConfiguration(PropertiesConfig::class.java)
                .withInitializer { it.environment.propertySources.addFirst(MapPropertySource("startup-setting-spec", settings)) }
                .run { verify(it) }
        }
    }

    @Nested
    @DisplayName("설정 파일")
    inner class SettingFile {

        @Test
        fun `DB 연결을 기다리는 시간은 3초다`() {
            val timeout = base.bind("spring.datasource.hikari.connection-timeout", Long::class.javaObjectType).orElse(null)

            assertThat(timeout).isEqualTo(3000L)
        }

        @Test
        fun `벌크헤드가 모두 설정돼 있고 DB 벌크헤드 이름은 그중 하나다`() {
            assertThat(base.bulkheadNames()).contains("orderDatabase", "publicContent", "passwordHash")
            assertThat(base.bulkheadNames()).contains(base.bind("hig.bulkhead.database-name", String::class.java).get())
        }

        @Test
        fun `DB 벌크헤드의 동시 허용 수는 기본과 로컬 모두 연결 풀보다 작다`() {
            listOf(base, local).forEach { binder ->
                val permits = binder.bind(DATABASE_PERMITS, Int::class.javaObjectType).get()
                val poolSize = binder.bind("spring.datasource.hikari.maximum-pool-size", Int::class.javaObjectType).get()

                assertThat(permits).isPositive().isLessThan(poolSize)
            }
        }

        @Test
        fun `코드가 쓰는 벌크헤드 이름은 모두 설정 파일에 있다`() {
            val annotated = annotatedBulkheadNames()
            val password = passwordBulkheadNames()

            assertThat(annotated).isNotEmpty()
            assertThat(password).isNotEmpty()
            assertThat(base.bulkheadNames()).containsAll(annotated + password)
        }

        private fun annotatedBulkheadNames(): Set<String> {
            val annotation = Bulkhead::class.java
            val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
                addIncludeFilter { reader, _ ->
                    reader.annotationMetadata.hasAnnotation(annotation.name) || reader.annotationMetadata.hasAnnotatedMethods(annotation.name)
                }
            }

            return scanner.findCandidateComponents("com.media.bus")
                .map { Class.forName(it.beanClassName) }
                .flatMap { type -> listOf(type.getAnnotation(annotation)) + type.declaredMethods.map { it.getAnnotation(annotation) } }
                .mapNotNull { it?.name }
                .toSet()
        }

        /** 빈 레지스트리로 만들어 보고 새로 생긴 이름을 읽는다. */
        private fun passwordBulkheadNames(): Set<String> {
            val registry = BulkheadRegistry.ofDefaults()
            val encoder = mockk<PasswordEncoder> { every { encode(any()) } returns "encoded" }
            PasswordVerifier(encoder, registry)

            return registry.allBulkheads.map { it.name }.toSet()
        }
    }

    private companion object {

        const val ORIGIN = "http://localhost:3000"
        const val BULKHEAD_INSTANCES = "resilience4j.bulkhead.instances"
        const val DATABASE_PERMITS = "$BULKHEAD_INSTANCES.orderdatabase.max-concurrent-calls"

        val VALID_SETTINGS = mapOf(
            "cors.allowed-origin" to ORIGIN,
            "cors.admin-allowed-origin" to "http://admin.localhost:3001",
            "reservation.hold.duration" to "7d",
            "reservation.hold.gate-ttl" to "5s",
            "reservation.hold.occupied-cache-ttl" to "30s",
            "reservation.hold.expiry-batch-size" to "100",
        )

        val base = binderOf("application.yml")
        val local = binderOf("application-local.yml", "application.yml")

        /** 환경변수가 섞이지 않게 파일만 읽는다. 앞에 적은 파일이 우선한다. */
        fun binderOf(vararg files: String): Binder {
            val sources = files.flatMap { YamlPropertySourceLoader().load(it, ClassPathResource(it)) }

            return Binder(ConfigurationPropertySources.from(sources), PropertySourcesPlaceholdersResolver(sources))
        }

        fun Binder.textMap(name: String): Map<String, String> =
            bind(name, Bindable.mapOf(String::class.java, String::class.java)).get()

        fun Binder.bulkheadNames(): Set<String> = textMap(BULKHEAD_INSTANCES).keys.map { it.substringBefore(".") }.toSet()
    }
}
