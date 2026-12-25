package com.media.bus.common.persistence

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.BaseTable
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.sql.SQLException
import java.util.*

/**
 * ## DB 제약 위반을 업무 예외로 바꾸는 도우미
 *
 * 지정한 SQLState만 바꾸고, 다른 DB 오류는 원인을 잃지 않게 그대로 내보내는지 확인한다.
 */
@DisplayName("translating·flushTranslating — 제약 위반 변환")
class ExposedFlushSpecTest {

    /** NOT NULL 위반을 DB에서 내기 위해 코드에서는 nullable로 두고, 실제 테이블은 [setUp]에서 NOT NULL로 만든다. */
    object FlushProbeTable : BaseTable("flush_probe") {

        val label = varchar("label", 50).nullable()
    }

    class FlushProbeEntity(
        id: EntityID<UUID>,
    ) : BaseEntity(id) {

        companion object : UUIDEntityClass<FlushProbeEntity>(FlushProbeTable)

        var label by FlushProbeTable.label
    }

    private lateinit var database: Database

    @BeforeEach
    fun setUp() {
        database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        transaction(database) {
            exec("CREATE TABLE flush_probe (id UUID PRIMARY KEY, label VARCHAR(50) NOT NULL UNIQUE)")
        }
    }

    @Test
    fun `성공하면 블록의 값을 돌려준다`() {
        val value = translating(SQLSTATE_UNIQUE_VIOLATION, ::duplicated) { "stored" }

        assertThat(value).isEqualTo("stored")
    }

    @Test
    fun `지정한 SQLState의 위반은 업무 예외로 바꾼다`() {
        val unique = exposedFailure("23505")
        val exclusion = exposedFailure("23P01")

        assertDuplicated(catchThrowable { translating<Unit>(SQLSTATE_UNIQUE_VIOLATION, ::duplicated) { throw unique } }, unique)
        assertDuplicated(catchThrowable { translating<Unit>(SQLSTATE_EXCLUSION_VIOLATION, ::duplicated) { throw exclusion } }, exclusion)
    }

    @Test
    fun `다른 SQLState와 다른 종류의 예외는 같은 객체를 다시 던진다`() {
        val failures = listOf(exposedFailure("23P01"), exposedFailure("23502"), SQLException("dummy", "23505"), IllegalStateException("dummy"))

        failures.forEach { failure ->
            assertThatThrownBy { translating<Unit>(SQLSTATE_UNIQUE_VIOLATION, ::duplicated) { throw failure } }.isSameAs(failure)
        }
    }

    @Test
    fun `쌓인 DAO INSERT의 유니크 위반은 업무 예외가 된다`() {
        transaction(database) { FlushProbeEntity.new { label = "same" } }

        val thrown = transaction(database) {
            FlushProbeEntity.new { label = "same" }
            val failure = catchThrowable { flushTranslating(SQLSTATE_UNIQUE_VIOLATION, ::duplicated) }
            rollback()

            failure
        }

        assertThat(thrown).isInstanceOfSatisfying(BusinessException::class.java) {
            assertThat(it.result).isEqualTo(CommonResult.DUPLICATE_USERNAME_FAIL)
        }
    }

    @Test
    fun `쌓인 DAO INSERT의 NOT NULL 위반은 바꾸지 않는다`() {
        val thrown = transaction(database) {
            FlushProbeEntity.new { label = null }
            val failure = catchThrowable { flushTranslating(SQLSTATE_UNIQUE_VIOLATION, ::duplicated) }
            rollback()

            failure
        }

        assertThat(thrown).isInstanceOfSatisfying(ExposedSQLException::class.java) {
            assertThat(it.sqlState).isEqualTo("23502")
        }
    }

    @Test
    fun `위반이 없으면 쌓인 DAO INSERT를 DB로 내보낸다`() {
        transaction(database) {
            FlushProbeEntity.new { label = "only" }
            flushTranslating(SQLSTATE_UNIQUE_VIOLATION, ::duplicated)
        }

        val labels = transaction(database) { FlushProbeTable.selectAll().map { it[FlushProbeTable.label] } }
        assertThat(labels).containsExactly("only")
    }

    private fun duplicated(violation: ExposedSQLException): BusinessException =
        BusinessException(CommonResult.DUPLICATE_USERNAME_FAIL, violation)

    private fun assertDuplicated(thrown: Throwable?, cause: ExposedSQLException) {
        assertThat(thrown).isInstanceOfSatisfying(BusinessException::class.java) {
            assertThat(it.result).isEqualTo(CommonResult.DUPLICATE_USERNAME_FAIL)
            assertThat(it.cause).isSameAs(cause)
        }
    }

    private fun exposedFailure(sqlState: String): ExposedSQLException =
        ExposedSQLException(SQLException("dummy", sqlState), emptyList(), mockk<Transaction>())
}
