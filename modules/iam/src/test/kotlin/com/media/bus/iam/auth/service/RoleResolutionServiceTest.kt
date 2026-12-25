package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.result.AuthResult
import io.mockk.every
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.util.*
import java.util.function.Consumer

@ExtendWith(MockKExtension::class)
@DisplayName("RoleResolutionService 단위 테스트")
class RoleResolutionServiceTest {

    @MockK
    private lateinit var memberRoleRepository: MemberRoleRepository

    @InjectMockKs
    private lateinit var roleResolutionService: RoleResolutionService

    private val testMemberId = UUID.randomUUID()

    @Test
    fun `정상 역할 반환`() {
        every { memberRoleRepository.findRoleMapByMemberIds(listOf(testMemberId)) } returns mapOf(testMemberId to "MEMBER")

        val result = roleResolutionService.resolveMemberType(testMemberId)

        assertThat(result).isEqualTo(MemberType.MEMBER)
    }

    @Test
    fun `역할 없음`() {
        every { memberRoleRepository.findRoleMapByMemberIds(listOf(testMemberId)) } returns emptyMap()

        assertThatThrownBy { roleResolutionService.resolveMemberType(testMemberId) }
            .isInstanceOf(ServiceException::class.java)
            .satisfies(
                Consumer { ex ->
                    assertThat((ex as ServiceException).result).isEqualTo(AuthResult.ROLE_NOT_FOUND)
                },
            )
    }

    @Test
    fun `ADMIN_MASTER 반환`() {
        every { memberRoleRepository.findRoleMapByMemberIds(listOf(testMemberId)) } returns mapOf(testMemberId to "ADMIN_MASTER")

        val result = roleResolutionService.resolveMemberType(testMemberId)

        assertThat(result).isEqualTo(MemberType.ADMIN_MASTER)
    }
}
