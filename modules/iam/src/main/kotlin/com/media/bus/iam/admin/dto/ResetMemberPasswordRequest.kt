package com.media.bus.iam.admin.dto

import com.media.bus.iam.support.*
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/** 회원 비밀번호 초기화 요청 DTO. 형식은 파트너 임시 비밀번호와 같다 */
@Schema(description = "회원 비밀번호 초기화 요청 DTO")
data class ResetMemberPasswordRequest(

    @param:Schema(description = "임시 비밀번호 (영문·숫자·특수문자 포함 8~72자)")
    @field:NotBlank(message = "비밀번호를 입력해주세요.")
    @field:Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_SIZE_MESSAGE)
    @field:Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_PATTERN_MESSAGE)
    val password: String,
)
