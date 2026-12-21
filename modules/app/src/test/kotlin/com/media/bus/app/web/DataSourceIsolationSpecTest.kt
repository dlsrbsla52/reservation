package com.media.bus.app.web

import com.zaxxer.hikari.HikariDataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import javax.sql.DataSource

/** 잠금을 얻은 뒤의 조회가 최신 상태를 보려면 격리 수준이 고정돼 있어야 한다 */
@BusAppContextTest
@DisplayName("DB 연결의 격리 수준")
class DataSourceIsolationSpecTest {

    @Autowired
    private lateinit var dataSource: DataSource

    @Test
    fun `앱의 DB 연결은 격리 수준을 READ COMMITTED로 고정한다`() {
        assertThat(dataSource.unwrap(HikariDataSource::class.java).transactionIsolation).isEqualTo("TRANSACTION_READ_COMMITTED")
    }
}
