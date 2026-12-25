package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SqlRecordingDataSource
import com.media.bus.app.support.SqlRecordingPostProcessor
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.entity.ContractCommissionOverrideTable
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.admin.repository.ManagerCommissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.member.repository.MemberRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.*
import javax.sql.DataSource

/** 잠그고 읽는 저장소 함수가 실제로 `FOR UPDATE` 문장을 만드는지 준비한 SQL로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, SqlRecordingPostProcessor::class)
@DisplayName("행을 잠그는 조회의 SQL")
class LockSqlTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var roleRepository: RoleRepository

    @Autowired
    private lateinit var managerCommissionRepository: ManagerCommissionRepository

    @Autowired
    private lateinit var contractCommissionOverrideRepository: ContractCommissionOverrideRepository

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        api.inTransaction { SchemaUtils.create(ContractCommissionOverrideTable) }
    }

    @Test
    fun `회원 한 명을 잠그고 읽는다`() = assertLocks("auth.member") { memberRepository.findByIdForUpdate(UUID.randomUUID()) }

    @Test
    fun `회원 여러 명을 ID 오름차순으로 잠그고 읽는다`() =
        assertLocks("auth.member", Regex("""order by \S*\bid asc for update$""")) {
            memberRepository.findAllByIdsForUpdate(setOf(UUID.randomUUID(), UUID.randomUUID()))
        }

    @Test
    fun `역할을 잠그고 읽는다`() = assertLocks("auth.role") { roleRepository.findByNameForUpdate(MemberType.ADMIN_MASTER.name) }

    @Test
    fun `기본 정산 비율을 잠그고 읽는다`() =
        assertLocks("auth.manager_commission") { managerCommissionRepository.findByMemberIdForUpdate(UUID.randomUUID()) }

    @Test
    fun `계약별 정산 비율을 잠그고 읽는다`() = assertLocks("auth.contract_commission_override") {
        contractCommissionOverrideRepository.findByContractIdForUpdate(UUID.randomUUID())
    }

    /** [read]가 그 테이블을 한 번만 조회하고, 그 문장이 [ending]으로 끝나는지 확인한다. 대소문자와 따옴표는 무시한다 */
    private fun assertLocks(
        table: String,
        ending: Regex = Regex("for update$"),
        read: () -> Unit,
    ) {
        val statements = (dataSource as SqlRecordingDataSource)
            .record { api.inTransaction { read() } }
            .map { it.lowercase(Locale.ROOT).replace("\"", "").trim() }
        val reads = statements.filter { Regex("""\bfrom ${Regex.escape(table)}\b""").containsMatchIn(it) }

        assertThat(reads).describedAs("$table 조회. 준비한 문장=$statements").hasSize(1)
        assertThat(reads.single()).containsPattern(ending.toPattern())
    }
}
