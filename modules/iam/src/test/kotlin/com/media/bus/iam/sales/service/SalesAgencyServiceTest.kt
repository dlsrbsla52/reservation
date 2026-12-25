package com.media.bus.iam.sales.service

import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.junit.jupiter.api.Test
import java.util.*

class SalesAgencyServiceTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesAgencyMemberTable) } }
    private val service = SalesAgencyService(SalesAgencyRepository(), SalesAgencyMemberRepository())
    private val adminId = UUID.randomUUID()

    @Test
    fun `대행사는 앞뒤 공백을 뺀 이름으로 거래 중 상태로 만들고 같은 이름은 거절한다`() {
        val created = database.tx { service.create("  대행사-A ", adminId) }

        assertThat(created.name).isEqualTo("대행사-A")
        assertThat(created.status).isEqualTo(SalesAgencyStatus.ACTIVE)
        database.assertRejected(AuthResult.SALES_AGENCY_NAME_DUPLICATED) { service.create("대행사-A", adminId) }
    }

    @Test
    fun `대행사를 수정하면 전후 값을 돌려주고 다른 대행사 이름으로는 바꿀 수 없다`() {
        val first = database.tx { service.create("대행사-A", adminId) }
        val second = database.tx { service.create("대행사-B", adminId) }
        val editor = UUID.randomUUID()

        val change = database.tx { service.update(first.id, "대행사-C", SalesAgencyStatus.INACTIVE, editor) }

        assertThat(change.before.name to change.before.status).isEqualTo("대행사-A" to SalesAgencyStatus.ACTIVE)
        assertThat(change.after.name to change.after.status).isEqualTo("대행사-C" to SalesAgencyStatus.INACTIVE)
        assertThat(change.after.updatedBy).isEqualTo(editor)
        database.assertRejected(AuthResult.SALES_AGENCY_NAME_DUPLICATED) {
            service.update(second.id, "대행사-C", SalesAgencyStatus.ACTIVE, adminId)
        }
        assertThat(database.tx { service.findAll(SalesAgencyStatus.ACTIVE) }.map { it.name }).containsExactly("대행사-B")
    }

    @Test
    fun `없는 대행사는 수정하거나 조회할 수 없다`() {
        database.assertRejected(AuthResult.SALES_AGENCY_NOT_FOUND) {
            service.update(UUID.randomUUID(), "대행사-A", SalesAgencyStatus.ACTIVE, adminId)
        }
        database.assertRejected(AuthResult.SALES_AGENCY_NOT_FOUND) { service.find(UUID.randomUUID()) }
    }
}
