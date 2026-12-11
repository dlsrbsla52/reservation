package com.media.bus.iam.audit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.json.JsonMapper

class AuditDetailTest {

    @ParameterizedTest
    @ValueSource(strings = ["욕설 신고", "첫 줄\n둘째 줄\r\n\t셋째", "따옴표 \" 와 역슬래시 \\", "\",\"admin\":\"true"])
    fun `어떤 사유를 넣어도 올바른 JSON이고 값이 그대로다`(reason: String) {
        val detail = JsonMapper.shared().readTree(auditDetail("reason" to reason))

        assertThat(detail.size()).isEqualTo(1)
        assertThat(detail.path("reason").asString()).isEqualTo(reason)
    }

    @Test
    fun `값이 없으면 null을 남긴다`() {
        assertThat(auditDetail("reason" to null)).isEqualTo("""{"reason":null}""")
    }
}
