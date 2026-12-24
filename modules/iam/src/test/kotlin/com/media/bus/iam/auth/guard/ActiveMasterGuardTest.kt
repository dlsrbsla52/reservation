package com.media.bus.iam.auth.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import io.mockk.every
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.util.*

@ExtendWith(MockKExtension::class)
@DisplayName("ActiveMasterGuard 단위 테스트")
class ActiveMasterGuardTest {

    @MockK private lateinit var roleRepository: RoleRepository

    @MockK private lateinit var memberRoleRepository: MemberRoleRepository

    @InjectMockKs private lateinit var guard: ActiveMasterGuard

    private val memberId = UUID.randomUUID()
    private val masterRole = MemberType.ADMIN_MASTER.name

    @Test
    fun `최고 관리자가 아니거나 역할이 없으면 잠그지 않고 통과한다`() {
        listOf(setOf(MemberType.ADMIN_USER.name), emptySet()).forEach { roleNames ->
            every { memberRoleRepository.findRoleNamesByMemberId(memberId) } returns roleNames

            guard.requireAnotherActiveMaster(memberId)
        }

        verify(exactly = 0) { roleRepository.findByNameForUpdate(any()) }
        verify(exactly = 0) { memberRoleRepository.existsOtherActiveMember(any(), any()) }
    }

    @Test
    fun `다른 활성 최고 관리자가 있으면 역할을 잠근 뒤 확인하고 통과한다`() {
        givenMaster(otherActiveMaster = true)

        guard.requireAnotherActiveMaster(memberId)

        verifyOrder {
            roleRepository.findByNameForUpdate(masterRole)
            memberRoleRepository.existsOtherActiveMember(masterRole, memberId)
        }
    }

    @Test
    fun `다른 활성 최고 관리자가 없으면 거절한다`() {
        givenMaster(otherActiveMaster = false)

        assertThatThrownBy { guard.requireAnotherActiveMaster(memberId) }
            .isInstanceOf(BusinessException::class.java)
            .extracting("result").isEqualTo(AuthResult.LAST_ACTIVE_MASTER)
    }

    private fun givenMaster(otherActiveMaster: Boolean) {
        every { memberRoleRepository.findRoleNamesByMemberId(memberId) } returns setOf(masterRole)
        every { roleRepository.findByNameForUpdate(masterRole) } returns mockk<RoleEntity>()
        every { memberRoleRepository.existsOtherActiveMember(masterRole, memberId) } returns otherActiveMaster
    }
}
