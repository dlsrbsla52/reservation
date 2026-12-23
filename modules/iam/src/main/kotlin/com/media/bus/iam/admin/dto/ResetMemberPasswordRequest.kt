package com.media.bus.iam.admin.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/** 회원 비밀번호 초기화 요청 DTO. 형식은 파트너 임시 비밀번호와 같다 */
@Schema(description = "회원 비밀번호 초기화 요청 DTO")
data class ResetMemberPasswordRequest(

    @param:Schema(description = "임시 비밀번호 (영문·숫자·특수문자 포함 8~72자)")
    @field:NotBlank(message = "비밀번호를 입력해주세요.")
    @field:Size(min = 8, max = 72, message = "비밀번호는 8자 이상 72자 이하로 입력해주세요.")
    @field:Pattern(
        regexp = "^(?=.*[A-Za-z])(?=.*\\d)(?=.*[@\$!%*#?&])[A-Za-z\\d@\$!%*#?&]+$",
        message = "비밀번호는 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다.",
    )
    val password: String,
)
