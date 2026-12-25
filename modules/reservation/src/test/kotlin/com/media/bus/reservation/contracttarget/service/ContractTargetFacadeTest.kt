package com.media.bus.reservation.contracttarget.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.contracttarget.dto.ContractTargetProfile
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.repository.ContractTargetRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.util.*

/** 등록과 수정이 같은 정리·검증을 거치는지 H2로 확인한다. 값은 지어낸 더미다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("계약 대상 정리와 검증")
class ContractTargetFacadeTest {

    private val db = Database.connect(
        url = "jdbc:h2:mem:contract_target_${UUID.randomUUID()};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )
    private val facade = ContractTargetFacade(ContractTargetService(ContractTargetRepository()))
    private val adminId = UUID.randomUUID()

    private val messy = ContractTargetProfile(
        name = "$FULL_WIDTH 더미\r\n 대상$NBSP",
        businessNo = " 123-45-67890 ",
        address = "\n가상시 나동\r 1층 ",
        memo = "$NBSP 첫 줄\n둘째 줄\n",
    )
    private val invalid = listOf(
        profile(name = "\r\n $FULL_WIDTH"),
        profile(name = "가".repeat(101)),
        profile(address = "가".repeat(201)),
        profile(memo = "가".repeat(501)),
        profile(businessNo = "123456789"),
        profile(businessNo = "12345abcde"),
        profile(businessNo = "123 4567890"),
    )

    @BeforeAll
    fun createTable() {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS reservation")
            SchemaUtils.create(ContractTargetTable)
        }
    }

    @BeforeEach
    fun clean() {
        transaction(db) { ContractTargetTable.deleteAll() }
    }

    @Test
    fun `등록은 줄바꿈과 앞뒤 공백과 하이픈을 정리해 사용 상태로 저장한다`() {
        val saved = find(create(messy).id)

        assertThat(saved.toProfile()).isEqualTo(CLEANED)
        assertThat(saved.status).isEqualTo(ContractTargetStatus.ACTIVE)
    }

    @Test
    fun `수정도 등록과 같이 정리하고 바뀐 칸 이름을 정해진 순서로 돌려준다`() {
        val id = create(profile()).id

        val change = update(id, messy, ContractTargetStatus.INACTIVE)

        assertThat(change.changedFields).containsExactly("name", "businessNo", "address", "memo", "status")
        assertThat(find(id).toProfile() to find(id).status).isEqualTo(CLEANED to ContractTargetStatus.INACTIVE)
    }

    @Test
    fun `정리한 값이 저장된 값과 같으면 바뀐 칸이 없다`() {
        val id = create(CLEANED).id

        assertThat(update(id, messy).changedFields).isEmpty()
    }

    @Test
    fun `이름이 아닌 칸은 정리해서 비면 null로 저장한다`() {
        val blank = ContractTargetProfile("더미", " - ", " \r\n ", "\n$FULL_WIDTH")
        val created = create(blank)
        val filled = create(CLEANED)

        val change = update(filled.id, blank)

        assertThat(listOf(created.toProfile(), change.target.toProfile())).containsOnly(ContractTargetProfile("더미", null, null, null))
        assertThat(change.changedFields).containsExactly("name", "businessNo", "address", "memo")
    }

    @Test
    fun `글자 수는 정리한 뒤에 세어 최대 길이까지 등록하고 수정한다`() {
        val longest = ContractTargetProfile("가".repeat(100), null, "나".repeat(200), "다".repeat(500))
        val padded = ContractTargetProfile(" ${longest.name}\n", null, " ${longest.address}\n", " ${longest.memo}\n")
        val other = create(profile())

        assertThat(create(padded).toProfile()).isEqualTo(longest)
        assertThat(update(other.id, padded).target.toProfile()).isEqualTo(longest)
    }

    @Test
    fun `정리한 값이 형식에 맞지 않으면 등록은 400이고 아무것도 저장하지 않는다`() {
        val results = invalid.map { assertThrows<BusinessException> { create(it) }.result }

        assertThat(results).containsOnly(CommonResult.VALIDATION_FAIL)
        assertThat(search(0, 20).totalCnt).isZero()
    }

    @Test
    fun `정리한 값이 형식에 맞지 않으면 수정은 대상이 없어도 400이고 저장된 값은 그대로다`() {
        val id = create(CLEANED).id

        val results = invalid.flatMap { broken ->
            listOf(id, UUID.randomUUID()).map { target -> assertThrows<BusinessException> { update(target, broken) }.result }
        }

        assertThat(results).containsOnly(CommonResult.VALIDATION_FAIL)
        assertThat(find(id).toProfile()).isEqualTo(CLEANED)
    }

    @Test
    fun `없는 대상을 수정하면 R0018이다`() {
        val missing = assertThrows<BusinessException> { update(UUID.randomUUID(), CLEANED) }

        assertThat(missing.result).isEqualTo(ReservationResult.CONTRACT_TARGET_NOT_FOUND)
    }

    @Test
    fun `쪽 번호는 0 이상 쪽 크기는 1에서 100으로 맞춘다`() {
        repeat(2) { create(CLEANED) }

        val low = search(-1, 0)
        val high = search(0, 500)

        assertThat(listOf(low.pageNum, low.pageRows, low.items.size)).containsExactly(0, 1, 1)
        assertThat(listOf(high.pageNum, high.pageRows, high.items.size)).containsExactly(0, 100, 2)
    }

    private fun profile(
        name: String = "처음 이름",
        businessNo: String? = "9999999999",
        address: String? = "처음 주소",
        memo: String? = "처음 메모",
    ) = ContractTargetProfile(name, businessNo, address, memo)

    private fun create(profile: ContractTargetProfile) = transaction(db) { facade.create(adminId, profile) }

    private fun update(
        id: UUID,
        profile: ContractTargetProfile,
        status: ContractTargetStatus = ContractTargetStatus.ACTIVE,
    ) = transaction(db) { facade.update(adminId, id, profile, status) }

    private fun find(id: UUID) = transaction(db) { facade.find(id) }

    private fun search(page: Int, size: Int) = transaction(db) { facade.search(ContractTargetSearchCondition(null, null), page, size) }

    private fun ContractTargetView.toProfile() = ContractTargetProfile(name, businessNo, address, memo)

    private companion object {

        const val FULL_WIDTH = "\u3000"
        const val NBSP = "\u00A0"

        val CLEANED = ContractTargetProfile("더미 대상", "1234567890", "가상시 나동 1층", "첫 줄\n둘째 줄")
    }
}
