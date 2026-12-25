package com.media.bus.iam.member.dto

import com.media.bus.iam.support.PHONE_NUMBER_PATTERN
import com.media.bus.iam.support.PHONE_NUMBER_PATTERN_MESSAGE
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern

@Schema(description = "회원 정보 수정 요청")
data class MemberModifyRequest(

    @param:Schema(description = "핸드폰 번호 (하이픈 제외, 숫자만)", example = "01012345678")
    @field:NotBlank(message = "핸드폰 번호를 입력해주세요.")
    @field:Pattern(regexp = PHONE_NUMBER_PATTERN, message = PHONE_NUMBER_PATTERN_MESSAGE)
    val phoneNumber: String,

    @param:Schema(description = "현재 이메일. 변경할 수 없으므로 생략하거나 지금 값과 같아야 한다", example = "example@example.com", nullable = true)
    val email: String? = null,
)
