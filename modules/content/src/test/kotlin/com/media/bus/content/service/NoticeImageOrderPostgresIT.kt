package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.contentTestContext
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 같은 이미지 여러 장을 서로 반대 순서로 동시에 저장해도 교착 없이 W0019가 되는지 실제 PostgreSQL로 확인한다(CONTENT_IT_JDBC_URL이 없으면 건너뜀) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(300)
@DisplayName("공지 이미지 저장 순서 PostgreSQL 검증")
class NoticeImageOrderPostgresIT {

    private lateinit var postgres: PostgresTestDatabase
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var notices: NoticeService
    private val storage = mockk<ContentStorage>()

    @BeforeAll
    fun setUp() {
        postgres = PostgresTestDatabase.create("CONTENT", "content_notice_order_it", "db/changelog/content/db.changelog-master.xml")
        context = contentTestContext(DriverManagerDataSource(postgres.url, postgres.user, postgres.password), storage)
        notices = context.getBean(NoticeService::class.java)
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        justRun { storage.deleteAfterCommit(any()) }
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        if (::postgres.isInitialized) postgres.close()
    }

    @Test
    fun `같은 이미지 여러 장을 반대 순서로 동시에 등록하면 하나만 요청 순서대로 저장되고 나머지는 W0019다`() {
        repeat(ROUNDS) {
            val keys = newKeys()

            val outcomes = race(List(CONCURRENCY) { index -> { notices.create(notice(ordered(keys, index))).images.map { it.key } } })

            assertOneWinner(keys, outcomes)
        }
    }

    @Test
    fun `여러 공지를 같은 이미지 여러 장으로 반대 순서로 동시에 수정하면 하나만 요청 순서대로 바뀌고 나머지는 W0019다`() {
        repeat(ROUNDS) {
            val keys = newKeys()
            val targets = List(CONCURRENCY) { notices.create(notice(emptyList())).id }

            val outcomes = race(
                targets.mapIndexed { index, id -> { notices.update(id, notice(ordered(keys, index))).images.map { it.key } } },
            )

            assertOneWinner(keys, outcomes)
        }
    }

    /** 요청마다 모든 이미지를 한 장씩 같이 확인하게 해 저장을 한꺼번에 시작시킨다. 실패는 결과 코드나 예외 이름으로 돌려준다 */
    private fun race(requests: List<() -> List<String>>): List<Any> {
        val barrier = CyclicBarrier(requests.size)
        every { storage.exists(any()) } answers {
            barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
            true
        }
        val pool = Executors.newFixedThreadPool(requests.size)

        return try {
            requests.map { request -> pool.submit(Callable { outcomeOf(request) }) }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun outcomeOf(request: () -> List<String>): Any {
        val saved = mutableListOf<List<String>>()
        val error: Throwable? = catchThrowable { saved += request() }

        return when (error) {
            null -> saved.first()
            is BusinessException -> error.result.code
            else -> error.toString().take(200)
        }
    }

    private fun assertOneWinner(keys: List<String>, outcomes: List<Any>) {
        assertThat(outcomes.filterNot { it is List<*> }).hasSize(CONCURRENCY - 1).containsOnly("W0019")
        assertThat(outcomes.first { it is List<*> }).isIn(keys, keys.reversed())
    }

    private fun ordered(keys: List<String>, index: Int) = if (index % 2 == 0) keys else keys.reversed()

    private fun newKeys() = List(10) { "notice/${UUID.randomUUID()}.webp" }

    private fun notice(keys: List<String>) = NoticeCommand(title = "공지", body = "본문", imageKeys = keys)

    private companion object {

        const val ROUNDS = 10
        const val CONCURRENCY = 8
        const val WAIT_SECONDS = 60L
    }
}
