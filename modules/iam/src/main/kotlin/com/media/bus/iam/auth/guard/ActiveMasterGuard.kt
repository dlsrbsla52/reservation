package com.media.bus.iam.auth.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.stereotype.Component
import java.util.*

/** 활성 최고 관리자가 한 명도 남지 않는 변경을 막는 Guard */
@Component
class ActiveMasterGuard(
    private val roleRepository: RoleRepository,
    private val memberRoleRepository: MemberRoleRepository,
) {

    /** 최고 관리자를 줄이기 전에 다른 활성 최고 관리자가 있는지 확인한다. 잠금이 커밋까지 이어지도록 호출한 쪽의 `@Transactional` 안에서만 부른다. */
    fun requireAnotherActiveMaster(memberId: UUID) {
        if (MASTER_ROLE !in memberRoleRepository.findRoleNamesByMemberId(memberId)) return

        roleRepository.findByNameForUpdate(MASTER_ROLE)

        if (!memberRoleRepository.existsOtherActiveMember(MASTER_ROLE, memberId)) {
            throw BusinessException(AuthResult.LAST_ACTIVE_MASTER)
        }
    }

    private companion object {

        val MASTER_ROLE = MemberType.ADMIN_MASTER.name
    }
}
