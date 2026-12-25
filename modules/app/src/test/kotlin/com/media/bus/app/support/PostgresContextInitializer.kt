package com.media.bus.app.support

import com.media.bus.common.test.PostgresTestDatabase
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext

/** 컨텍스트마다 빈 PostgreSQL DB를 만들고 H2 설정을 그 DB로 덮어 앱이 시작할 때 changelog를 적용하게 한다. DB는 JVM이 끝날 때 지운다 */
class PostgresContextInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {

    override fun initialize(applicationContext: ConfigurableApplicationContext) {
        val database = PostgresTestDatabase.create("RESERVATION", "app_it", null)

        TestPropertyValues.of(
            mapOf(
                "spring.datasource.url" to database.url,
                "spring.datasource.driver-class-name" to "org.postgresql.Driver",
                "spring.datasource.username" to database.user,
                "spring.datasource.password" to database.password,
                "spring.liquibase.enabled" to "true",
            ),
        ).applyTo(applicationContext)
    }
}
