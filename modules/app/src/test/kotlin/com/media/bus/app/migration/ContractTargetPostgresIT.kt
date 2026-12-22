package com.media.bus.app.migration

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.repository.ContractTargetRepository
import com.media.bus.reservation.contracttarget.service.ContractTargetFacade
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.result.ReservationResult
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.DriverManager
import java.sql.SQLException
import java.util.*

/** 계약 대상 테이블(V008)을 실제 PostgreSQL에 적용하고 저장·검색(공백·대소문자 무시 포함)·수정·사업자등록번호 CHECK를 확인한다(기본 비활성). 값은 지어낸 더미다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@DisplayName("계약 대상 PostgreSQL 검증")
class ContractTargetPostgresIT {

    private lateinit var db: Database
    private lateinit var url: String
    private val user = System.getenv("RESERVATION_IT_DB_USER") ?: "postgres"
    private val password = System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it"
    private val service = ContractTargetService(ContractTargetRepository())
    private val facade = ContractTargetFacade(service)
    private val adminId = UUID.randomUUID()

    @BeforeAll
    fun setUp() {
        url = System.getenv("RESERVATION_IT_JDBC_URL")
        DriverManager.getConnection(url, user, password).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/reservation/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    /** 같은 DB에서 먼저 돈 부킹 테스트의 승인 그룹이 계약 대상을 가리키므로(V009 FK) 그룹과 그 부킹부터 지운다 */
    @BeforeEach
    fun clean() {
        transaction(db) {
            val grouped = ReservationTable.select(ReservationTable.id).where { ReservationTable.confirmGroupId.isNotNull() }
            ReservationHistoryTable.deleteWhere { ReservationHistoryTable.reservationId inSubQuery grouped }
            BookingConfirmItemTable.deleteAll()
            ReservationTable.deleteWhere { ReservationTable.confirmGroupId.isNotNull() }
            BookingConfirmGroupTable.deleteAll()
            ContractTargetTable.deleteAll()
        }
    }

    @Test
    fun `저장한 대상을 그대로 읽고 하이픈을 넣은 번호와 번호의 일부로 찾는다`() {
        val created = transaction(db) { facade.create(adminId, CreateContractTargetCommand("더미 병원", "123-45-67890", "더미 주소", "더미 메모")) }
        val other = transaction(db) { facade.create(adminId, CreateContractTargetCommand("다른 대상", "9876543210", null, null)) }

        val found = transaction(db) { facade.find(created.id) }
        val byHyphen = search("123-45-67890")
        val byPart = search("456")

        assertThat(listOf(found.name, found.businessNo, found.address, found.memo, found.status))
            .containsExactly("더미 병원", "1234567890", "더미 주소", "더미 메모", ContractTargetStatus.ACTIVE)
        assertThat(byHyphen).containsExactly(created.id)
        assertThat(byPart).containsExactly(created.id)
        assertThat(search("다른")).containsExactly(other.id)
    }

    @Test
    fun `검색어의 퍼센트와 밑줄은 글자 그대로 찾고 결과는 최근 등록순이다`() {
        val first = transaction(db) { facade.create(adminId, CreateContractTargetCommand("할인_100%", null, null, null)) }
        val second = transaction(db) { facade.create(adminId, CreateContractTargetCommand("할인A100X", null, null, null)) }
        val third = transaction(db) { facade.create(adminId, CreateContractTargetCommand("할인_100% 분원", null, null, null)) }

        assertThat(search("_100%")).containsExactly(third.id, first.id)
        assertThat(search("할인")).containsExactly(third.id, second.id, first.id)
    }

    @Test
    fun `이름과 주소는 줄바꿈과 앞뒤 공백을 빼고 저장하고 공백과 영문 대소문자를 무시하고 찾는다`() {
        val spaced = transaction(db) {
            facade.create(adminId, CreateContractTargetCommand("$FULL_WIDTH 더미\r\n 병원$NBSP", null, "\n가상시 나동 1층 ", " 더미 메모\n"))
        }
        val english = transaction(db) { facade.create(adminId, CreateContractTargetCommand("Mixed Case Clinic", null, "Sample Tower B1", null)) }

        assertThat(listOf(spaced.name, spaced.address, spaced.memo)).containsExactly("더미 병원", "가상시 나동 1층", "더미 메모")
        assertThat(search("더미병원")).containsExactly(spaced.id)
        assertThat(search("더 미${FULL_WIDTH}병원$NBSP")).containsExactly(spaced.id)
        assertThat(search("가상시나동1층")).containsExactly(spaced.id)
        assertThat(search("mixedcase CLINIC")).containsExactly(english.id)
        assertThat(search("SAMPLE towerb1")).containsExactly(english.id)
        assertThat(search("$FULL_WIDTH $NBSP")).containsExactly(english.id, spaced.id)
    }

    @Test
    fun `칸 안에 든 탭과 NBSP와 전각 공백과 줄바꿈도 검색에서 무시한다`() {
        val id = insertRaw("1234567890", name = "가\t나${NBSP}다${FULL_WIDTH}라\r\n마 바")

        assertThat(search("가나다라마바")).containsExactly(id)
        assertThat(search("가 나 다")).containsExactly(id)
    }

    @Test
    fun `수정은 행을 잠그고 바뀐 칸만 돌려주며 사용 중지된 대상은 requireActive가 R0019다`() {
        val created = transaction(db) { facade.create(adminId, CreateContractTargetCommand("더미 병원", "1234567890", null, null)) }

        val sameNumber = transaction(db) {
            facade.update(adminId, created.id, UpdateContractTargetCommand("더미 병원", "12-3456-7890", null, null, ContractTargetStatus.ACTIVE))
        }
        val stopped = transaction(db) {
            facade.update(adminId, created.id, UpdateContractTargetCommand("더미 병원", null, null, null, ContractTargetStatus.INACTIVE))
        }
        val inactive = assertThrows<BusinessException> { transaction(db) { service.requireActive(created.id) } }
        val missing = assertThrows<BusinessException> { transaction(db) { service.requireActive(UUID.randomUUID()) } }

        assertThat(sameNumber.changedFields).isEmpty()
        assertThat(stopped.changedFields).containsExactly("businessNo", "status")
        assertThat(inactive.result).isEqualTo(ReservationResult.CONTRACT_TARGET_INACTIVE)
        assertThat(missing.result).isEqualTo(ReservationResult.CONTRACT_TARGET_NOT_FOUND)
        assertThat(search("", ContractTargetStatus.INACTIVE)).containsExactly(created.id)
    }

    @Test
    fun `사업자등록번호 CHECK는 숫자 10자리가 아닌 값을 DB에서 막는다`() {
        val rejected = listOf("123-456789", "123456789", " 123456789", "12345abcde").map { businessNo ->
            assertThrows<SQLException> { insertRaw(businessNo) }.sqlState
        }

        insertRaw("1234567890")
        insertRaw(null)

        assertThat(rejected).containsOnly("23514")
        assertThat(search("")).hasSize(2)
    }

    private fun search(keyword: String, status: ContractTargetStatus? = null): List<UUID> =
        transaction(db) { facade.search(ContractTargetSearchCondition(keyword, status), 0, 100).items.map { it.id } }

    private fun insertRaw(businessNo: String?, name: String = "직접 넣은 대상"): UUID {
        val id = UUID.randomUUID()
        DriverManager.getConnection(url, user, password).use { connection ->
            connection.prepareStatement(
                "INSERT INTO reservation.contract_target (id, name, business_no, status, created_by, updated_by) VALUES (?, ?, ?, 'ACTIVE', ?, ?)",
            ).use {
                it.setObject(1, id)
                it.setString(2, name)
                it.setString(3, businessNo)
                it.setObject(4, adminId)
                it.setObject(5, adminId)
                it.executeUpdate()
            }
        }

        return id
    }

    private companion object {

        const val FULL_WIDTH = "\u3000"
        const val NBSP = "\u00A0"
    }
}
