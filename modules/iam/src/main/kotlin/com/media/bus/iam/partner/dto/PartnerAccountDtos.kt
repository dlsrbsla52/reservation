package com.media.bus.iam.partner.dto

import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.support.*
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime
import java.util.*

/** 파트너 계정 만들기 요청. 형식은 관리자 계정 만들기와 같다 */
data class CreatePartnerAccountRequest(
    @param:Schema(description = "로그인 아이디 (4~50자, 영문·숫자·언더스코어)")
    @field:NotBlank(message = "아이디를 입력해주세요.")
    @field:Size(min = 4, max = 50, message = "아이디는 4자 이상 50자 이하로 입력해주세요.")
    @field:Pattern(regexp = "^[a-zA-Z0-9_]+$", message = "아이디는 영문, 숫자, 언더스코어(_)만 사용 가능합니다.")
    val loginId: String,
    @param:Schema(description = "첫 비밀번호 (영문·숫자·특수문자 포함 8~72자)")
    @field:NotBlank(message = "비밀번호를 입력해주세요.")
    @field:Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_SIZE_MESSAGE)
    @field:Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_PATTERN_MESSAGE)
    val password: String,
    @param:Schema(description = "이메일 주소")
    @field:NotBlank(message = "이메일을 입력해주세요.")
    @field:Email(message = "올바른 이메일 형식을 입력해주세요.")
    @field:Size(max = 100, message = "이메일은 100자 이하로 입력해주세요.")
    val email: String,
    @param:Schema(description = "핸드폰 번호 (숫자만)")
    @field:NotBlank(message = "핸드폰 번호를 입력해주세요.")
    @field:Pattern(regexp = PHONE_NUMBER_PATTERN, message = PHONE_NUMBER_PATTERN_MESSAGE)
    val phoneNumber: String,
    @param:Schema(description = "직원 이름 (10자 이하)")
    @field:NotBlank(message = "이름을 입력해주세요.")
    @field:Size(max = 10, message = "이름은 10자 이하로 입력해주세요.")
    val memberName: String,
)

/** 임시 비밀번호 다시 발급 요청 */
data class ReissuePartnerPasswordRequest(
    @param:Schema(description = "임시 비밀번호 (영문·숫자·특수문자 포함 8~72자)")
    @field:NotBlank(message = "비밀번호를 입력해주세요.")
    @field:Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_SIZE_MESSAGE)
    @field:Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_PATTERN_MESSAGE)
    val password: String,
)

/** 파트너 계정 */
data class PartnerAccount(
    val memberId: UUID,
    val loginId: String,
    val memberName: String,
    val email: String,
    val phoneNumber: String,
    val status: MemberStatus,
    val passwordChangeRequired: Boolean,
    val createdAt: OffsetDateTime,
)
