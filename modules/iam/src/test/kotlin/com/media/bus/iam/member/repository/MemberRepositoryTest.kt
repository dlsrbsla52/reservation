package com.media.bus.iam.member.repository

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** MemberRepository Exposed 단위 테스트 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberRepositoryTest {

    private lateinit var memberRepository: MemberRepository

    @BeforeAll
    fun setUp() {
        Database.connect(
            url = "jdbc:h2:mem:iamtest;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            driver = "org.h2.Driver",
        )
        transaction {
            exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(MemberTable)
        }
        memberRepository = MemberRepository()
    }

    @Test
    fun `UUID를 지정해 멤버를 생성하면 그 ID가 그대로 저장된다`() {
        transaction {
            val specificId = UuidV7.generate()
            val member = MemberEntity.new(specificId) {
                loginId = "manual_user"
                password = "password123!"
                email = "manual@example.com"
                phoneNumber = "01012345678"
                emailVerified = false
                status = MemberStatus.ACTIVE
                businessNumber = null
                memberName = "테스트"
            }

            val found = memberRepository.findById(member.id.value)
            assertThat(found).isNotNull
            assertThat(checkNotNull(found).loginId).isEqualTo("manual_user")
            assertThat(found.id.value).isEqualTo(specificId)
        }
    }

    @Test
    fun `UuidV7로 생성한 멤버에는 UUID가 부여된다`() {
        transaction {
            val ts = System.currentTimeMillis()
            val member = MemberEntity.new(UuidV7.generate()) {
                loginId = "auto_user_$ts"
                password = "password123!"
                email = "auto_$ts@example.com"
                phoneNumber = "01087654321"
                emailVerified = false
                status = MemberStatus.ACTIVE
                businessNumber = null
                memberName = "테스트"
            }

            assertThat(member.id.value).isNotNull
            assertThat(member.loginId).startsWith("auto_user_")
        }
    }

    @Test
    fun `existsByLoginId는 존재하는 loginId면 true를 반환한다`() {
        transaction {
            val ts = System.currentTimeMillis()
            MemberEntity.new(UuidV7.generate()) {
                loginId = "exists_user_$ts"
                password = "pw"
                email = "exists_$ts@example.com"
                phoneNumber = "01011112222"
                emailVerified = false
                status = MemberStatus.ACTIVE
                businessNumber = null
                memberName = "테스트"
            }

            assertThat(memberRepository.existsByLoginId("exists_user_$ts")).isTrue
            assertThat(memberRepository.existsByLoginId("nonexistent_$ts")).isFalse
        }
    }

    @Test
    fun `이메일은 대소문자와 앞뒤 공백을 무시하고 찾고 여럿이면 글자가 같은 회원만 고른다`() {
        transaction {
            val single = saveMember("mail_single", "Single@Example.test")
            saveMember("mail_lower", "twin@example.test")
            val upper = saveMember("mail_upper", "Twin@example.test")

            assertThat(memberRepository.findByEmail(" single@example.TEST ")?.id).isEqualTo(single.id)
            assertThat(memberRepository.findByEmail("Twin@example.test")?.id).isEqualTo(upper.id)
            assertThat(memberRepository.findByEmail("TWIN@example.test")).isNull()
            assertThat(memberRepository.existsByEmail("TWIN@example.test")).isTrue
            assertThat(memberRepository.existsByEmail("none@example.test")).isFalse
        }
    }

    @Test
    fun `여러 회원은 ID 오름차순으로 잠그고 읽는다`() {
        transaction {
            val ids = (1..3).map { saveMember("lock_$it", "lock_$it@example.test").id.value }

            assertThat(memberRepository.findAllByIdsForUpdate(ids.reversed().toSet()).map { it.id.value }).containsExactlyElementsOf(ids)
        }
    }

    private fun saveMember(loginId: String, email: String): MemberEntity = MemberEntity.new(UuidV7.generate()) {
        this.loginId = loginId
        this.password = "dummy-password"
        this.email = email
        this.phoneNumber = "01000000000"
        this.emailVerified = false
        this.status = MemberStatus.ACTIVE
        this.memberName = "이메일"
    }

    @Test
    fun `아이디 찾기는 활성과 비활성 회원만 조회한다`() {
        transaction {
            MemberStatus.entries.forEach { state ->
                val key = "lookup_${state.name}"
                MemberEntity.new {
                    loginId = key
                    password = "dummy-password"
                    email = "$key@example.test"
                    phoneNumber = "01000000000"
                    emailVerified = false
                    status = state
                    memberName = "찾기테스트"
                }
                val found = memberRepository.findMe(
                    com.media.bus.iam.member.dto.FindMeRequest("찾기테스트", null, "$key@example.test"),
                )
                assertThat(found != null).isEqualTo(state in listOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE))
            }
        }
    }
}
