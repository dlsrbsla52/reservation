package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.BulkheadRegistry
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.util.*

/** 비밀번호 계산(BCrypt)을 모아 동시에 도는 수를 제한하는 빈. CPU를 오래 쓰므로 트랜잭션 밖에서 부른다. */
@Component
class PasswordVerifier(
    private val passwordEncoder: PasswordEncoder,
    bulkheadRegistry: BulkheadRegistry,
) {

    private val bulkhead = bulkheadRegistry.bulkhead(BULKHEAD_NAME)

    private val dummyHash = encode(UUID.randomUUID().toString())

    /** 비밀번호가 맞는지 확인한다. 회원이 없어 해시가 null이어도 같은 시간을 써서 아이디가 있는지 드러나지 않게 한다. */
    fun matches(rawPassword: String, passwordHash: String?): Boolean {
        val matched = bulkhead.executeSupplier { passwordEncoder.matches(rawPassword, passwordHash ?: dummyHash) }

        return matched && passwordHash != null
    }

    /** 비밀번호를 저장할 해시로 바꾼다. */
    fun encode(rawPassword: String): String = bulkhead.executeSupplier {
        passwordEncoder.encode(rawPassword) ?: throw ServiceException(CommonResult.ERROR)
    }

    private companion object {

        const val BULKHEAD_NAME = "passwordHash"
    }
}
