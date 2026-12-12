package com.media.bus.iam.auth.session

import com.media.bus.contract.security.LoginSite
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 로그인 세션 유지 시간 설정 */
@ConfigurationProperties(prefix = "auth.session")
data class LoginSessionProperties(
    val user: Lifetime = Lifetime(idleTimeout = Duration.ofDays(7), maxLifetime = Duration.ofDays(30)),
    val admin: Lifetime = Lifetime(idleTimeout = Duration.ofMinutes(30), maxLifetime = Duration.ofHours(12)),
    val recheckInterval: Duration = Duration.ofMinutes(5),
) {

    /** 쓰지 않으면 만료되는 시간과, 계속 써도 다시 로그인해야 하는 최대 시간 */
    data class Lifetime(
        val idleTimeout: Duration,
        val maxLifetime: Duration,
    )

    /** 사이트에 맞는 유지 시간을 돌려준다. */
    fun lifetimeOf(site: LoginSite): Lifetime = when (site) {
        LoginSite.USER -> user
        LoginSite.ADMIN -> admin
    }
}
