package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.grade.GradeTestDatabase.Companion.BASE_DATE
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus

/** 등급표 만들기 진입점이 다른 모듈의 요청 검증에 기대지 않고 메모 길이와 올릴 줄 수를 직접 검증하는지 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급표 만들기 입력 검증")
class StopGradeInputSpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @ParameterizedTest(name = "메모 {0}자")
    @ValueSource(ints = [201, 300])
    fun `메모가 200자를 넘으면 입력 오류이고 등급표를 만들지 않는다`(length: Int) {
        val rejection = rejectionOf { db.gradeService.create(BASE_DATE, 1, "가".repeat(length), db.adminId) }

        assertThat(rejection?.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        assertThat(rejection?.result?.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(db.tableStatuses()).isEmpty()
    }

    @ParameterizedTest(name = "줄 수 {0}")
    @ValueSource(ints = [0, -1, Int.MIN_VALUE])
    fun `올릴 줄 수가 1보다 작으면 입력 오류이고 등급표를 만들지 않는다`(declaredCount: Int) {
        val rejection = rejectionOf { db.gradeService.create(BASE_DATE, declaredCount, null, db.adminId) }

        assertThat(rejection?.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        assertThat(rejection?.result?.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(db.tableStatuses()).isEmpty()
    }

    @Test
    fun `메모 200자와 빈 메모와 메모 없음, 줄 수 1은 받는다`() {
        val made = listOf("가".repeat(200), "", null).map { memo -> db.tx { db.gradeService.create(BASE_DATE, 1, memo, db.adminId) } }

        assertThat(made.first().memo).isEqualTo("가".repeat(200))
        assertThat(made.map { it.declaredCount }).containsOnly(1)
        assertThat(db.tableStatuses().keys).containsExactlyInAnyOrderElementsOf(made.map { it.id })
    }

    private fun rejectionOf(block: () -> Unit): BusinessException? =
        try {
            db.tx(block)
            null
        } catch (e: BusinessException) {
            e
        }
}
