package com.media.bus.iam.support

const val PASSWORD_MIN_LENGTH = 8
const val PASSWORD_MAX_LENGTH = 72
const val PASSWORD_SIZE_MESSAGE = "비밀번호는 8자 이상 72자 이하로 입력해주세요."
const val PASSWORD_PATTERN = "^(?=.*[A-Za-z])(?=.*\\d)(?=.*[@\$!%*#?&])[A-Za-z\\d@\$!%*#?&]+$"
const val PASSWORD_PATTERN_MESSAGE = "비밀번호는 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다."

const val PHONE_NUMBER_PATTERN = "^01[016789]\\d{7,8}$"
const val PHONE_NUMBER_PATTERN_MESSAGE = "올바른 핸드폰 번호를 입력해주세요. (예: 01012345678)"
