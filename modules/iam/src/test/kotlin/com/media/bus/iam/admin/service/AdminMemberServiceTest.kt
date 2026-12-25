package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.guard.AdminRegisterRequestValidator
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.PermissionEntity
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.dto.MemberWithRole
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.entity.enumerated.MemberStatusAction
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.member.repository.MemberStatusHistoryRepository
import io.mockk.*
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.OffsetDateTime
import java.util.*
import java.util.function.Consumer

@ExtendWith(MockKExtension::class)
@DisplayName("AdminMemberService 단위 테스트")
class AdminMemberServiceTest {

    @MockK private lateinit var roleRepository: RoleRepository

    @MockK private lateinit var commissionService: AdminCommissionService

    @MockK private lateinit var adminRegisterRequestValidator: AdminRegisterRequestValidator

    @MockK private lateinit var memberRepository: MemberRepository

    @MockK private lateinit var roleResolutionService: RoleResolutionService

    @MockK private lateinit var loginSessionService: LoginSessionService

    @MockK private lateinit var memberRoleRepository: MemberRoleRepository

    @MockK private lateinit var rolePermissionRepository: RolePermissionRepository

    @MockK private lateinit var memberStatusHistoryRepository: MemberStatusHistoryRepository

    @MockK private lateinit var activeMasterGuard: ActiveMasterGuard

    @InjectMockKs private lateinit var adminMemberService: AdminMemberService

    private val requesterId = UUID.randomUUID()
    private val targetMemberId = UUID.randomUUID()

    private fun mockMember(id: UUID = targetMemberId, status: MemberStatus = MemberStatus.ACTIVE): MemberEntity {
        val member = mockk<MemberEntity>(relaxUnitFun = true)
        val entityId = mockk<EntityID<UUID>>()
        every { entityId.value } returns id
        every { member.id } returns entityId
        every { member.loginId } returns "testuser"
        every { member.email } returns "test@example.com"
        every { member.phoneNumber } returns "01012345678"
        every { member.memberName } returns "테스트"
        every { member.status } returns status
        every { member.emailVerified } returns true
        every { member.businessNumber } returns null
        every { member.createdAt } returns OffsetDateTime.now()
        every { member.updatedAt } returns OffsetDateTime.now()
        every { member.transition(any(), any(), any()) } answers { firstArg<MemberStatusAction>().requireAllowed(status) }

        return member
    }

    private fun mockRole(name: String = "MEMBER"): RoleEntity {
        val role = mockk<RoleEntity>(relaxUnitFun = true)
        val entityId = mockk<EntityID<UUID>>()
        every { entityId.value } returns UUID.randomUUID()
        every { role.id } returns entityId
        every { role.name } returns name
        every { role.displayName } returns "일반 회원"

        return role
    }

    private fun mockPermission(name: String = "READ"): PermissionEntity {
        val perm = mockk<PermissionEntity>(relaxUnitFun = true)
        val entityId = mockk<EntityID<UUID>>()
        every { entityId.value } returns UUID.randomUUID()
        every { perm.id } returns entityId
        every { perm.name } returns name
        every { perm.displayName } returns "조회"

        return perm
    }

    @Nested
    @DisplayName("findAllMembers")
    inner class FindAllMembers {

        @Test
        fun `정상 조회`() {
            val member = mockMember()
            every { memberRepository.findAllPaged(0, 20) } returns listOf(member)
            every { memberRepository.count() } returns 1L
            every { roleResolutionService.resolveTypesForMembers(listOf(targetMemberId)) } returns
                mapOf(targetMemberId to MemberType.MEMBER)

            val result = adminMemberService.findAllMembers(0, 20)

            assertThat(result.items).hasSize(1)
            assertThat(result.totalCnt).isEqualTo(1L)
            assertThat(result.pageRows).isEqualTo(20)
            assertThat(result.pageNum).isEqualTo(0)
        }
    }

    @Nested
    @DisplayName("findMemberDetail")
    inner class FindMemberDetail {

        @Test
        fun `정상 조회`() {
            val member = mockMember()
            val role = mockRole()
            val permission = mockPermission()
            val memberRole = mockk<MemberRoleEntity>(relaxUnitFun = true)
            every { memberRole.role } returns role

            every { memberRepository.findById(targetMemberId) } returns member
            every { memberRoleRepository.findByMemberId(targetMemberId) } returns memberRole
            every { rolePermissionRepository.findPermissionsByRoleId(any()) } returns listOf(permission)

            val result = adminMemberService.findMemberDetail(targetMemberId)

            assertThat(result.memberId).isEqualTo(targetMemberId)
            assertThat(result.role.name).isEqualTo("MEMBER")
            assertThat(result.permissions).hasSize(1)
        }

        @Test
        fun `회원 없음`() {
            every { memberRepository.findById(targetMemberId) } returns null

            assertThatThrownBy { adminMemberService.findMemberDetail(targetMemberId) }
                .isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.MEMBER_NOT_FOUND)
                    },
                )
        }
    }

    @Nested
    @DisplayName("suspendMember")
    inner class SuspendMember {

        @Test
        fun `정상 정지`() {
            val member = mockMember()
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(requester, member)
            every { activeMasterGuard.requireAnotherActiveMaster(targetMemberId) } just Runs

            adminMemberService.suspendMember(requesterId, targetMemberId, "이용약관 위반")

            verifyOrder {
                activeMasterGuard.requireAnotherActiveMaster(targetMemberId)
                member.transition(MemberStatusAction.SUSPEND, "이용약관 위반", requester)
            }
        }

        @Test
        fun `자기 자신 정지`() {
            assertThatThrownBy { adminMemberService.suspendMember(targetMemberId, targetMemberId, "사유") }
                .isInstanceOf(BusinessException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BusinessException).result).isEqualTo(AuthResult.CANNOT_SUSPEND_SELF)
                    },
                )
        }

        @Test
        fun `이미 정지된 회원이면 상태와 이력을 바꾸지 않고 마지막 최고 관리자인지도 보지 않는다`() {
            val member = mockMember(status = MemberStatus.SUSPENDED)
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(member, requester)

            adminMemberService.suspendMember(requesterId, targetMemberId, "사유")

            verify(exactly = 0) { member.transition(any(), any(), any()) }
            verify(exactly = 0) { activeMasterGuard.requireAnotherActiveMaster(any()) }
        }

        @Test
        fun `탈퇴한 회원`() {
            val member = mockMember(status = MemberStatus.WITHDRAWN)
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(member, requester)

            assertThatThrownBy { adminMemberService.suspendMember(requesterId, targetMemberId, "사유") }
                .isInstanceOf(BusinessException::class.java)
                .extracting("result").isEqualTo(AuthResult.MEMBER_NOT_ACTIVE)
        }
    }

    @Nested
    @DisplayName("활성이 아닌 요청자")
    inner class InactiveRequester {

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `정지와 해제와 비밀번호 초기화를 거절하고 대상을 바꾸지 않는다`(status: MemberStatus) {
            val member = mockMember(status = MemberStatus.SUSPENDED)
            val requester = mockMember(id = requesterId, status = status)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(member, requester)

            assertTargetWorksRejected()
            verify(exactly = 0) { member.transition(any(), any(), any()) }
            verify(exactly = 0) { member.reissuePassword(any()) }
        }

        @Test
        fun `요청자와 대상이 모두 없으면 요청자를 먼저 거절한다`() {
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns emptyList()

            assertTargetWorksRejected()
        }

        @Test
        fun `관리자 계정 생성은 정지됐거나 없는 요청자면 입력을 보기 전에 거절한다`() {
            listOf(mockMember(id = requesterId, status = MemberStatus.SUSPENDED), null).forEach { requester ->
                every { memberRepository.findByIdForUpdate(requesterId) } returns requester

                assertRejected { adminMemberService.createAdminMember(requesterId, mockk(), "encoded") }
            }

            verify { listOf(adminRegisterRequestValidator, roleRepository, commissionService) wasNot Called }
        }

        private fun assertTargetWorksRejected() = listOf<() -> Unit>(
            { adminMemberService.suspendMember(requesterId, targetMemberId, "사유") },
            { adminMemberService.unsuspendMember(requesterId, targetMemberId, "사유") },
            { adminMemberService.resetPassword(requesterId, targetMemberId, "encoded") },
        ).forEach(::assertRejected)

        private fun assertRejected(work: () -> Unit) {
            assertThatThrownBy { work() }.extracting("result").isEqualTo(AuthResult.REQUESTER_NOT_ACTIVE)
        }
    }

    @Nested
    @DisplayName("unsuspendMember")
    inner class UnsuspendMember {

        @Test
        fun `정상 해제`() {
            val member = mockMember(status = MemberStatus.SUSPENDED)
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(member, requester)

            adminMemberService.unsuspendMember(requesterId, targetMemberId, "경고 조치 완료")

            verify { member.transition(MemberStatusAction.UNSUSPEND, "경고 조치 완료", requester) }
        }

        @Test
        fun `회원 없음`() {
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(requester)

            assertThatThrownBy { adminMemberService.unsuspendMember(requesterId, targetMemberId, "사유") }
                .extracting("result").isEqualTo(AuthResult.MEMBER_NOT_FOUND)
        }

        @Test
        fun `자기 자신 해제`() {
            assertThatThrownBy { adminMemberService.unsuspendMember(targetMemberId, targetMemberId, "사유") }
                .extracting("result").isEqualTo(AuthResult.CANNOT_UNSUSPEND_SELF)
        }

        @Test
        fun `비SUSPENDED 회원`() {
            val member = mockMember(status = MemberStatus.ACTIVE)
            val requester = mockMember(id = requesterId)
            every { memberRepository.findAllByIdsForUpdate(setOf(targetMemberId, requesterId)) } returns listOf(member, requester)

            assertThatThrownBy { adminMemberService.unsuspendMember(requesterId, targetMemberId, "사유") }
                .isInstanceOf(BusinessException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BusinessException).result).isEqualTo(AuthResult.MEMBER_NOT_SUSPENDED)
                    },
                )
        }
    }

    @Test
    fun `searchMembers 정상`() {
        val member = mockMember()
        every { memberRepository.searchByKeyword("test") } returns listOf(MemberWithRole(member, "MEMBER"))

        val result = adminMemberService.searchMembers("test")

        assertThat(result).hasSize(1)
        assertThat(result[0].loginId).isEqualTo("testuser")
    }
}
