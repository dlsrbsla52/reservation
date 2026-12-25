package com.media.bus.iam.admin.service

import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.iam.admin.dto.AssignPermissionRequest
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.PermissionRepository
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.member.repository.MemberRepository
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.sql.Connection
import java.util.*

/** 같은 역할에 같은 권한을 동시에 할당하면 하나만 저장되고 나머지는 409인지 실제 PostgreSQL로 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("역할 권한 동시 할당 PostgreSQL 검증")
class RolePermissionRacePostgresIT {

    private lateinit var database: PostgresTestDatabase
    private lateinit var race: LockRace
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var service: AdminAuthorizationService

    @BeforeAll
    fun setUp() {
        database = PostgresTestDatabase.create("IAM", "iam_it_role_permission_race", "db/changelog/iam/db.changelog-master.xml")
        race = LockRace(database)
        context = lockRaceContext(database, AdminAuthorizationService::class.java) {
            AdminAuthorizationService(
                RoleRepository(),
                PermissionRepository(),
                RolePermissionRepository(),
                mockk<MemberRoleRepository>(),
                MemberRepository(),
                mockk<AdminCommissionService>(),
                mockk<ActiveMasterGuard>(),
            )
        }
        service = context.getBean(AdminAuthorizationService::class.java)
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        if (::database.isInitialized) database.close()
    }

    @Test
    fun `같은 역할에 같은 권한을 동시에 할당하면 매번 하나만 성공하고 나머지는 모두 A0005(409)이며 매핑은 한 줄이다`() {
        repeat(ROUNDS) {
            val roleId = newRole()
            val requesterIds = List(CONCURRENCY) { newRequester() }

            val outcomes = race.overlap(
                requests = CONCURRENCY,
                hold = { it.insertMapping(roleId) },
                finish = Connection::rollback,
            ) { index -> service.assignPermissionToRole(requesterIds[index], roleId, AssignPermissionRequest(PERMISSION)) }

            assertThat(outcomes.filterNotNull()).hasSize(CONCURRENCY - 1).containsOnly("A0005/409")
            assertThat(permissionsOf(roleId)).containsExactly(PERMISSION)
        }
    }

    @Test
    fun `같은 매핑이 커밋되기 전에 할당하면 그 커밋을 기다린 뒤 A0005(409)이고 매핑은 한 줄이다`() {
        val roleId = newRole()
        val requesterId = newRequester()

        val outcomes = race.overlap(
            requests = 1,
            hold = { it.insertMapping(roleId) },
            finish = Connection::commit,
        ) { service.assignPermissionToRole(requesterId, roleId, AssignPermissionRequest(PERMISSION)) }

        assertThat(outcomes).containsExactly("A0005/409")
        assertThat(permissionsOf(roleId)).containsExactly(PERMISSION)
    }

    /** 아무 권한도 없는 역할을 만든다 */
    private fun newRole(): UUID = UUID.randomUUID().also {
        race.execute("INSERT INTO auth.role (id, name, display_name) VALUES (?, ?, '테스트 역할')", it, "IT_${it.toString().take(8)}")
    }

    /** 활성 회원을 만든다. 할당은 요청자 행을 잠그므로, 할당끼리 겹치게 하려면 요청마다 다른 회원을 쓴다 */
    private fun newRequester(): UUID = UUID.randomUUID().also {
        val loginId = "it_${it.toString().replace("-", "")}"
        race.execute(
            "INSERT INTO auth.member (id, login_id, password, email, phone_number, member_name, status) " +
                "VALUES (?, ?, 'encoded', ?, '01000000000', '테스트', 'ACTIVE')",
            it,
            loginId,
            "$loginId@example.com",
        )
    }

    private fun Connection.insertMapping(roleId: UUID) = runSql(
        "INSERT INTO auth.role_permission (id, role_id, permission_id, created_at, updated_at) " +
            "SELECT gen_random_uuid(), ?, id, now(), now() FROM auth.permission WHERE name = '$PERMISSION'",
        roleId,
    )

    private fun permissionsOf(roleId: UUID): List<String> = race.query(
        "SELECT p.name FROM auth.role_permission rp JOIN auth.permission p ON p.id = rp.permission_id WHERE rp.role_id = ?",
        roleId,
    )

    private companion object {

        const val ROUNDS = 10
        const val CONCURRENCY = 6
        const val PERMISSION = "READ"
    }
}
