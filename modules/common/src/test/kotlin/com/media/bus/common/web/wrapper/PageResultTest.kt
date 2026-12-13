package com.media.bus.common.web.wrapper

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@DisplayName("PageResult")
class PageResultTest {

    private fun <E> page(
        items: List<E>,
        totalCnt: Long = items.size.toLong(),
        pageRows: Int = 10,
        pageNum: Int = 1,
    ) = PageResult(items = items, totalCnt = totalCnt, pageRows = pageRows, pageNum = pageNum)

    @Nested
    @DisplayName("생성")
    inner class CreateTest {

        @Test
        fun `넘긴 items와 페이징 메타를 그대로 가진다`() {
            val result = page(listOf(10, 20, 30), totalCnt = 3L, pageRows = 10, pageNum = 1)

            assertThat(result.items).containsExactly(10, 20, 30)
            assertThat(result.totalCnt).isEqualTo(3L)
            assertThat(result.pageRows).isEqualTo(10)
            assertThat(result.pageNum).isEqualTo(1)
        }

        @Test
        fun `마지막 페이지는 totalCnt보다 items가 적을 수 있다`() {
            val result = page(listOf(1, 2), totalCnt = 12L, pageRows = 10, pageNum = 2)

            assertThat(result.items).hasSize(2)
            assertThat(result.totalCnt).isEqualTo(12L)
        }

        @Test
        fun `빈 결과는 totalCnt가 0이고 items가 비어 있다`() {
            val result = page(emptyList<String>())

            assertThat(result.items).isEmpty()
            assertThat(result.totalCnt).isZero()
        }
    }

    @Nested
    @DisplayName("map")
    inner class MapTest {

        @Test
        fun `items만 순서대로 변환하고 페이징 메타는 그대로 둔다`() {
            val result = page(listOf(1, 2, 3), totalCnt = 42L, pageRows = 3, pageNum = 7).map { "no-$it" }

            assertThat(result.items).containsExactly("no-1", "no-2", "no-3")
            assertThat(result.totalCnt).isEqualTo(42L)
            assertThat(result.pageRows).isEqualTo(3)
            assertThat(result.pageNum).isEqualTo(7)
        }

        @Test
        fun `원본 페이지는 바뀌지 않는다`() {
            val source = page(listOf(1, 2))

            source.map { it * 10 }

            assertThat(source.items).containsExactly(1, 2)
        }

        @Test
        fun `빈 페이지를 변환해도 메타는 그대로다`() {
            val result = page(emptyList<Int>(), totalCnt = 0L, pageRows = 20, pageNum = 0).map { it.toString() }

            assertThat(result.items).isEmpty()
            assertThat(result.pageRows).isEqualTo(20)
            assertThat(result.pageNum).isZero()
        }
    }

    @Nested
    @DisplayName("equals / hashCode")
    inner class EqualsHashCodeTest {

        @Test
        fun `동일한 내용의 두 PageResult는 동등하다`() {
            val a = page(listOf("x"), totalCnt = 10L, pageRows = 5)
            val b = page(listOf("x"), totalCnt = 10L, pageRows = 5)

            assertThat(a).isEqualTo(b)
            assertThat(a.hashCode()).isEqualTo(b.hashCode())
        }

        @Test
        fun `items 내용이 다르면 동등하지 않다`() {
            val a = page(listOf("x"), totalCnt = 10L, pageRows = 5)
            val b = page(listOf("y"), totalCnt = 10L, pageRows = 5)

            assertThat(a).isNotEqualTo(b)
        }

        @Test
        fun `totalCnt가 다르면 동등하지 않다`() {
            val a = page(listOf("x"), totalCnt = 10L, pageRows = 5)
            val b = page(listOf("x"), totalCnt = 99L, pageRows = 5)

            assertThat(a).isNotEqualTo(b)
        }
    }

    @Nested
    @DisplayName("toString")
    inner class ToStringTest {

        @Test
        fun `toString에 items, totalCnt, pageRows, pageNum이 포함된다`() {
            val str = page(listOf("hello"), totalCnt = 42L, pageRows = 20, pageNum = 3).toString()

            assertThat(str).contains("hello", "42", "3", "20")
        }
    }
}
