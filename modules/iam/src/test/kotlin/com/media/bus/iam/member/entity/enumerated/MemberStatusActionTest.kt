package com.media.bus.iam.member.entity.enumerated

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.auth.result.AuthResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@DisplayName("회원 상태 전이표")
class MemberStatusActionTest {

    private data class Rule(
        val allowed: Set<MemberStatus>,
        val to: MemberStatus,
        val rejection: Result,
    )

    private fun ruleOf(action: MemberStatusAction): Rule = when (action) {
        MemberStatusAction.SUSPEND ->
            Rule(setOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE), MemberStatus.SUSPENDED, AuthResult.MEMBER_NOT_ACTIVE)

        MemberStatusAction.UNSUSPEND ->
            Rule(setOf(MemberStatus.SUSPENDED), MemberStatus.ACTIVE, AuthResult.MEMBER_NOT_SUSPENDED)

        MemberStatusAction.DEACTIVATE ->
            Rule(setOf(MemberStatus.ACTIVE), MemberStatus.INACTIVE, AuthResult.MEMBER_NOT_ACTIVE)

        MemberStatusAction.REACTIVATE ->
            Rule(setOf(MemberStatus.INACTIVE), MemberStatus.ACTIVE, CommonResult.ACCOUNT_NOT_INACTIVE_FAIL)

        MemberStatusAction.WITHDRAW -> Rule(
            setOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE, MemberStatus.SUSPENDED),
            MemberStatus.WITHDRAWN,
            AuthResult.MEMBER_NOT_ACTIVE,
        )
    }

    @ParameterizedTest
    @EnumSource(MemberStatusAction::class)
    fun `정한 상태에서만 허용하고 나머지는 정한 코드로 거절한다`(action: MemberStatusAction) {
        val rule = ruleOf(action)

        assertThat(action.to).isEqualTo(rule.to)
        MemberStatus.entries.forEach { current ->
            if (current in rule.allowed) {
                assertThatCode { action.requireAllowed(current) }.doesNotThrowAnyException()
            } else {
                assertThatThrownBy { action.requireAllowed(current) }
                    .isInstanceOf(BusinessException::class.java)
                    .extracting("result")
                    .isEqualTo(rule.rejection)
            }
        }
    }

    @Test
    fun `탈퇴한 회원의 상태는 어떤 동작으로도 바꿀 수 없다`() {
        assertThat(MemberStatusAction.entries).noneMatch { MemberStatus.WITHDRAWN in it.from }
    }

    @Test
    fun `이름으로 동작을 찾고 모르는 이름이면 null이다`() {
        assertThat(MemberStatusAction.fromName("SUSPEND")).isEqualTo(MemberStatusAction.SUSPEND)
        assertThat(MemberStatusAction.fromName("UNKNOWN")).isNull()
    }
}
