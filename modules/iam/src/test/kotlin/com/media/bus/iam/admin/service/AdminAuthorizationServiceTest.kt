package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BaseException
import com.media.bus.iam.admin.dto.AssignPermissionRequest
import com.media.bus.iam.admin.dto.ChangeMemberRoleRequest
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.PermissionEntity
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RolePermissionEntity
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.PermissionRepository
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.*
import java.util.function.Consumer

@ExtendWith(MockKExtension::class)
@DisplayName("AdminAuthorizationService 단위 테스트")
class AdminAuthorizationServiceTest {

    @MockK private lateinit var roleRepository: RoleRepository

    @MockK private lateinit var permissionRepository: PermissionRepository

    @MockK private lateinit var rolePermissionRepository: RolePermissionRepository

    @MockK private lateinit var memberRoleRepository: MemberRoleRepository

    @MockK private lateinit var memberRepository: MemberRepository

    @MockK private lateinit var commissionService: AdminCommissionService

    @MockK private lateinit var activeMasterGuard: ActiveMasterGuard

    @InjectMockKs private lateinit var service: AdminAuthorizationService

    private val requesterId = UUID.randomUUID()
    private val testRoleId = UUID.randomUUID()
    private val testMemberId = UUID.randomUUID()

    private fun givenActiveRequester() {
        val requester = mockk<MemberEntity> { every { status } returns MemberStatus.ACTIVE }
        every { memberRepository.findByIdForUpdate(requesterId) } returns requester
    }

    private fun mockRole(name: String = "MEMBER"): RoleEntity {
        val role = mockk<RoleEntity>(relaxUnitFun = true)
        val entityId = mockk<EntityID<UUID>>()
        every { entityId.value } returns testRoleId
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

    private fun mockRolePermission(permission: PermissionEntity): RolePermissionEntity {
        val rp = mockk<RolePermissionEntity>(relaxUnitFun = true)
        every { rp.permission } returns permission

        return rp
    }

    @Test
    fun `findAllRoles 정상`() {
        val role = mockRole()
        every { roleRepository.findAll() } returns listOf(role)

        val result = service.findAllRoles()

        assertThat(result).hasSize(1)
        assertThat(result[0].name).isEqualTo("MEMBER")
    }

    @Nested
    @DisplayName("findRoleDetail")
    inner class FindRoleDetail {

        @Test
        fun `정상 조회`() {
            val role = mockRole()
            val permission = mockPermission()
            every { roleRepository.findById(testRoleId) } returns role
            every { rolePermissionRepository.findPermissionsByRoleId(testRoleId) } returns listOf(permission)

            val result = service.findRoleDetail(testRoleId)

            assertThat(result.name).isEqualTo("MEMBER")
            assertThat(result.permissions).hasSize(1)
        }

        @Test
        fun `역할 없음`() {
            every { roleRepository.findById(testRoleId) } returns null

            assertThatThrownBy { service.findRoleDetail(testRoleId) }
                .isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.ROLE_NOT_FOUND)
                    },
                )
        }
    }

    @Test
    fun `findAllPermissions 정상`() {
        val perm = mockPermission()
        every { permissionRepository.findAll() } returns listOf(perm)

        val result = service.findAllPermissions()

        assertThat(result).hasSize(1)
        assertThat(result[0].name).isEqualTo("READ")
    }

    @Nested
    @DisplayName("findPermissionsByRoleId")
    inner class FindPermissionsByRoleId {

        @Test
        fun `정상 조회`() {
            val role = mockRole()
            val perm = mockPermission()
            every { roleRepository.findById(testRoleId) } returns role
            every { rolePermissionRepository.findPermissionsByRoleId(testRoleId) } returns listOf(perm)

            val result = service.findPermissionsByRoleId(testRoleId)

            assertThat(result).hasSize(1)
        }

        @Test
        fun `역할 없음`() {
            every { roleRepository.findById(testRoleId) } returns null

            assertThatThrownBy { service.findPermissionsByRoleId(testRoleId) }
                .isInstanceOf(BaseException::class.java)
        }
    }

    @Nested
    @DisplayName("assignPermissionToRole")
    inner class AssignPermission {

        @BeforeEach
        fun setUp() = givenActiveRequester()

        @Test
        fun `역할 없음`() {
            every { roleRepository.findById(testRoleId) } returns null

            assertThatThrownBy {
                service.assignPermissionToRole(requesterId, testRoleId, AssignPermissionRequest("READ"))
            }.isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.ROLE_NOT_FOUND)
                    },
                )
        }

        @Test
        fun `권한 없음`() {
            val role = mockRole()
            every { roleRepository.findById(testRoleId) } returns role
            every { permissionRepository.findByName("UNKNOWN") } returns null

            assertThatThrownBy {
                service.assignPermissionToRole(requesterId, testRoleId, AssignPermissionRequest("UNKNOWN"))
            }.isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.PERMISSION_NOT_FOUND)
                    },
                )
        }

        @Test
        fun `이미 할당됨`() {
            val role = mockRole()
            val perm = mockPermission()
            every { roleRepository.findById(testRoleId) } returns role
            every { permissionRepository.findByName("READ") } returns perm
            every { rolePermissionRepository.findByRoleIdAndPermissionName(testRoleId, "READ") } returns mockRolePermission(perm)

            assertThatThrownBy {
                service.assignPermissionToRole(requesterId, testRoleId, AssignPermissionRequest("READ"))
            }.isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.ROLE_PERMISSION_ALREADY_EXISTS)
                    },
                )
        }
    }

    @Nested
    @DisplayName("revokePermissionFromRole")
    inner class RevokePermission {

        @BeforeEach
        fun setUp() = givenActiveRequester()

        @Test
        fun `역할 없음`() {
            every { roleRepository.findById(testRoleId) } returns null

            assertThatThrownBy { service.revokePermissionFromRole(requesterId, testRoleId, "READ") }
                .isInstanceOf(BaseException::class.java)
        }

        @Test
        fun `매핑 없음`() {
            val role = mockRole()
            every { roleRepository.findById(testRoleId) } returns role
            every { rolePermissionRepository.findByRoleIdAndPermissionName(testRoleId, "READ") } returns null

            assertThatThrownBy { service.revokePermissionFromRole(requesterId, testRoleId, "READ") }
                .isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.ROLE_PERMISSION_NOT_FOUND)
                    },
                )
        }
    }

    @Nested
    @DisplayName("findMemberRole")
    inner class FindMemberRole {

        @Test
        fun `정상 조회`() {
            val role = mockRole()
            val perm = mockPermission()
            val memberRole = mockk<MemberRoleEntity>(relaxUnitFun = true)
            every { memberRole.role } returns role
            every { memberRoleRepository.findByMemberId(testMemberId) } returns memberRole
            every { rolePermissionRepository.findPermissionsByRoleId(any()) } returns listOf(perm)

            val result = service.findMemberRole(testMemberId)

            assertThat(result.role.name).isEqualTo("MEMBER")
        }

        @Test
        fun `역할 없음`() {
            every { memberRoleRepository.findByMemberId(testMemberId) } returns null

            assertThatThrownBy { service.findMemberRole(testMemberId) }
                .isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.MEMBER_ROLE_NOT_FOUND)
                    },
                )
        }
    }

    @Nested
    @DisplayName("changeMemberRole")
    inner class ChangeMemberRole {

        private fun mockMember(id: UUID, status: MemberStatus = MemberStatus.ACTIVE): MemberEntity {
            val entityId = mockk<EntityID<UUID>>()
            every { entityId.value } returns id

            return mockk<MemberEntity> {
                every { this@mockk.id } returns entityId
                every { this@mockk.status } returns status
            }
        }

        private fun givenLocked(vararg members: MemberEntity) {
            every { memberRepository.findAllByIdsForUpdate(setOf(testMemberId, requesterId)) } returns members.toList()
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `요청자가 활성이 아니면 역할을 보지 않고 거절한다`(status: MemberStatus) {
            givenLocked(mockMember(testMemberId), mockMember(requesterId, status))

            assertThatThrownBy {
                service.changeMemberRole(requesterId, testMemberId, ChangeMemberRoleRequest("ADMIN_USER"))
            }.extracting("result").isEqualTo(AuthResult.REQUESTER_NOT_ACTIVE)
            verify { listOf(roleRepository, memberRoleRepository, activeMasterGuard, commissionService) wasNot Called }
        }

        @Test
        fun `관리자 역할로 바꾸면 요청자 이름으로 기본 정산 비율을 챙기고 바꾸기 전 역할을 돌려준다`() {
            val newRole = mockRole("ADMIN_USER")
            val previousRole = mockRole("MEMBER")
            val memberRole = mockk<MemberRoleEntity>(relaxUnitFun = true)
            every { memberRole.role } returns previousRole
            givenLocked(mockMember(testMemberId), mockMember(requesterId))
            every { roleRepository.findByName("ADMIN_USER") } returns newRole
            every { memberRoleRepository.findByMemberId(testMemberId) } returns memberRole
            every { activeMasterGuard.requireAnotherActiveMaster(testMemberId) } just Runs
            every { commissionService.ensureManagerCommission(testMemberId, requesterId) } just Runs

            val previousRoleName = service.changeMemberRole(requesterId, testMemberId, ChangeMemberRoleRequest("ADMIN_USER"))

            assertThat(previousRoleName).isEqualTo("MEMBER")
            verify { memberRole.role = newRole }
            verify(exactly = 1) { commissionService.ensureManagerCommission(testMemberId, requesterId) }
        }

        @Test
        fun `일반 회원 역할로 바꾸면 정산 비율을 만들지 않는다`() {
            val newRole = mockRole("MEMBER")
            val previousRole = mockRole("ADMIN_USER")
            val memberRole = mockk<MemberRoleEntity>(relaxUnitFun = true)
            every { memberRole.role } returns previousRole
            givenLocked(mockMember(testMemberId), mockMember(requesterId))
            every { roleRepository.findByName("MEMBER") } returns newRole
            every { memberRoleRepository.findByMemberId(testMemberId) } returns memberRole
            every { activeMasterGuard.requireAnotherActiveMaster(testMemberId) } just Runs

            service.changeMemberRole(requesterId, testMemberId, ChangeMemberRoleRequest("MEMBER"))

            verify { memberRole.role = newRole }
            verify(exactly = 0) { commissionService.ensureManagerCommission(any(), any()) }
        }

        @Test
        fun `회원 없음`() {
            givenLocked(mockMember(requesterId))

            assertThatThrownBy {
                service.changeMemberRole(requesterId, testMemberId, ChangeMemberRoleRequest("ADMIN_USER"))
            }.isInstanceOf(BaseException::class.java)
                .extracting("result").isEqualTo(AuthResult.MEMBER_NOT_FOUND)
        }

        @Test
        fun `역할 없음`() {
            givenLocked(mockMember(testMemberId), mockMember(requesterId))
            every { roleRepository.findByName("UNKNOWN") } returns null

            assertThatThrownBy {
                service.changeMemberRole(requesterId, testMemberId, ChangeMemberRoleRequest("UNKNOWN"))
            }.isInstanceOf(BaseException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BaseException).result).isEqualTo(AuthResult.ROLE_NOT_FOUND)
                    },
                )
        }
    }
}
