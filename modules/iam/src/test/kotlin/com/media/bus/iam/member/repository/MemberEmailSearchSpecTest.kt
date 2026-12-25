package com.media.bus.iam.member.repository

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.dto.MemberSearchCondition
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.dto.SellerSearchCondition
import com.media.bus.iam.sales.salesCalendarOn
import com.media.bus.iam.sales.sellerTypeService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.*

/** 회원 검색과 판매자 검색이 이메일만 대소문자를 구분하지 않는지 H2로 확인한다 */
@DisplayName("이메일 대소문자 무시 검색")
class MemberEmailSearchSpecTest {

    private val database = SalesTestDatabase()
    private val repository = MemberRepository()
    private val today = LocalDate.of(2030, 3, 15)
    private val sellerService = sellerTypeService(salesCalendarOn(today))
    private val roleNames = setOf(MemberType.ADMIN_USER.name)

    @Test
    fun `키워드 검색은 소문자로 저장된 회원과 대문자가 섞여 저장된 회원을 검색어의 대소문자와 상관없이 찾는다`() {
        val (lower, mixed) = saveLowerAndMixed()

        assertThat(LOWER_KEYWORDS.map(::byKeyword)).containsOnly(listOf(lower))
        assertThat(MIXED_KEYWORDS.map(::byKeyword)).containsOnly(listOf(mixed))
    }

    @Test
    fun `조건 검색과 건수는 소문자로 저장된 회원과 대문자가 섞여 저장된 회원을 검색어의 대소문자와 상관없이 찾는다`() {
        val (lower, mixed) = saveLowerAndMixed()

        assertThat(LOWER_KEYWORDS.map(::byCondition)).containsOnly(listOf(lower))
        assertThat(MIXED_KEYWORDS.map(::byCondition)).containsOnly(listOf(mixed))
        assertThat((LOWER_KEYWORDS + MIXED_KEYWORDS).map(::countByCondition)).containsOnly(1L)
    }

    @Test
    fun `판매자 검색은 소문자로 저장된 회원과 대문자가 섞여 저장된 회원을 검색어의 대소문자와 상관없이 찾는다`() {
        val (lower, mixed) = saveLowerAndMixed()

        assertThat(LOWER_KEYWORDS.map(::bySeller)).containsOnly(listOf(lower) to 1L)
        assertThat(MIXED_KEYWORDS.map(::bySeller)).containsOnly(listOf(mixed) to 1L)
    }

    @Test
    fun `이메일의 퍼센트와 밑줄은 대소문자가 달라도 글자 그대로 찾는다`() {
        val percent = save("member_1", "Sale%Kim@example.com")
        save("member_2", "SaleXKim@example.com")
        val underscore = save("member_3", "Shop_Lee@example.com")
        save("member_4", "ShopXLee@example.com")

        listOf("sale%kim" to percent, "SHOP_LEE" to underscore).forEach { (keyword, expected) ->
            assertThat(byKeyword(keyword)).describedAs(keyword).containsExactly(expected)
            assertThat(byCondition(keyword)).describedAs(keyword).containsExactly(expected)
            assertThat(countByCondition(keyword)).describedAs(keyword).isEqualTo(1L)
            assertThat(bySeller(keyword)).describedAs(keyword).isEqualTo(listOf(expected) to 1L)
        }
    }

    @Test
    fun `아이디와 이름은 지금처럼 대소문자를 구분해 찾는다`() {
        val member = save("CaseKim", "other@example.com", "Abc이름")

        listOf("CaseKim", "Abc이름").forEach { keyword ->
            assertThat(byKeyword(keyword)).describedAs(keyword).containsExactly(member)
            assertThat(byCondition(keyword)).describedAs(keyword).containsExactly(member)
            assertThat(bySeller(keyword)).describedAs(keyword).isEqualTo(listOf(member) to 1L)
        }
        listOf("casekim", "CASEKIM", "abc이름").forEach { keyword ->
            assertThat(byKeyword(keyword)).describedAs(keyword).isEmpty()
            assertThat(byCondition(keyword)).describedAs(keyword).isEmpty()
            assertThat(countByCondition(keyword)).describedAs(keyword).isZero()
            assertThat(bySeller(keyword)).describedAs(keyword).isEqualTo(emptyList<UUID>() to 0L)
        }
    }

    private fun saveLowerAndMixed(): Pair<UUID, UUID> =
        save("member_1", "sora.kim@example.com") to save("member_2", "Mina.LEE@Example.COM")

    /** 회원을 만든 뒤 아이디와 이메일을 정리하지 않은 원문으로 바꿔 넣는다 */
    private fun save(
        loginId: String,
        storedEmail: String,
        name: String = "테스트",
    ): UUID {
        val memberId = database.saveMember(MemberType.ADMIN_USER, name = name)
        database.tx {
            MemberTable.update({ MemberTable.id eq memberId }) {
                it[MemberTable.loginId] = loginId
                it[MemberTable.email] = storedEmail
            }
        }

        return memberId
    }

    private fun byKeyword(keyword: String): List<UUID> = database.tx { repository.searchByKeyword(keyword).map { it.member.id.value } }

    private fun byCondition(keyword: String): List<UUID> =
        database.tx { repository.searchByCondition(MemberSearchCondition(keyword = keyword), roleNames).map { it.member.id.value } }

    private fun countByCondition(keyword: String): Long =
        database.tx { repository.countByCondition(MemberSearchCondition(keyword = keyword), roleNames) }

    private fun bySeller(keyword: String): Pair<List<UUID>, Long> = database.tx {
        val page = sellerService.findSellers(SellerSearchCondition(today, null, keyword, 0, 20))
        page.items.map { it.memberId } to page.totalCnt
    }

    private companion object {

        val LOWER_KEYWORDS = listOf("SORA.KIM@EXAMPLE", "sora.kim@example", "SoRa.kIm@ExAmple")
        val MIXED_KEYWORDS = listOf("MINA.LEE@EXAMPLE", "mina.lee@example", "mInA.lEe@eXAMPLE")
    }
}
