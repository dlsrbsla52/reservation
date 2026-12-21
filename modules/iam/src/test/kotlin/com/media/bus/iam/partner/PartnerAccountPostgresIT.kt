package com.media.bus.iam.partner

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.partner.entity.SalesAgencyMemberEntity
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.DriverManager
import java.util.*

/** 파트너 역할·권한과 회사 연결 테이블(V015)을 실제 PostgreSQL에 changelog를 적용해 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("파트너 계정 changelog PostgreSQL 검증")
class PartnerAccountPostgresIT {

    private lateinit var db: Database
    private val adminId = UUID.randomUUID()

    @BeforeAll
    fun setUp() {
        val url = System.getenv("IAM_IT_JDBC_URL")
        val user = System.getenv("IAM_IT_DB_USER") ?: "postgres"
        val password = System.getenv("IAM_IT_DB_PASSWORD") ?: "it"
        DriverManager.getConnection(url, user, password).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/iam/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(
            url = url,
            driver = "org.postgresql.Driver",
            user = user,
            password = password,
            databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
        )
    }

    @Test
    fun `PARTNER 역할은 READ와 WRITE 권한만 가진다`() {
        val permissions = transaction(db) { RolePermissionRepository().findPermissionNamesByRoleName(MemberType.PARTNER.name).toSet() }

        assertThat(permissions).containsExactlyInAnyOrder("READ", "WRITE")
    }

    @Test
    fun `회사와 계정을 연결하면 등록한 관리자와 시각이 함께 저장된다`() {
        val agencyId = saveAgency()
        val memberId = saveMember()

        link(agencyId, memberId)

        val saved = transaction(db) {
            SalesAgencyMemberEntity.find { SalesAgencyMemberTable.memberId eq memberId }.single().let {
                Triple(it.agencyId, it.createdBy, it.createdAt)
            }
        }
        assertThat(saved.first to saved.second).isEqualTo(agencyId to adminId)
        assertThat(saved.third).isNotNull()
    }

    @Test
    fun `한 회사에 계정을 여러 개 둘 수 있지만 한 계정은 회사 하나에만 연결된다`() {
        val agencyId = saveAgency()
        val memberId = saveMember()

        link(agencyId, memberId)
        link(agencyId, saveMember())

        assertThat(sqlStateOf { link(saveAgency(), memberId) }).isEqualTo("23505")
    }

    @Test
    fun `없는 회사나 없는 회원은 연결할 수 없다`() {
        assertThat(sqlStateOf { link(UUID.randomUUID(), saveMember()) }).isEqualTo("23503")
        assertThat(sqlStateOf { link(saveAgency(), UUID.randomUUID()) }).isEqualTo("23503")
    }

    private fun link(agencyId: UUID, memberId: UUID) {
        transaction(db) { SalesAgencyMemberEntity.create(agencyId, memberId, adminId) }
    }

    private fun saveAgency(): UUID = transaction(db) { SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID()}", adminId).id.value }

    private fun saveMember(): UUID = transaction(db) {
        val loginId = "ptn_${UUID.randomUUID().toString().take(8)}"
        MemberEntity.createAdmin(loginId, "encoded", "$loginId@example.com", "01012345678", "테스트직원").id.value
    }

    private fun sqlStateOf(block: () -> Unit): String? = catchThrowableOfType(ExposedSQLException::class.java) { block() }?.sqlState
}
