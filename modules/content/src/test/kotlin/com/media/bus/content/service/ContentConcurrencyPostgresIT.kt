package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.FaqCommand
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.contentTestContext
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 콘텐츠 등록·수정·삭제·순서 변경이 겹칠 때의 결과를 실제 PostgreSQL로 확인한다(CONTENT_IT_JDBC_URL이 없으면 건너뜀) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(300)
@DisplayName("콘텐츠 동시 요청 PostgreSQL 검증")
class ContentConcurrencyPostgresIT {

    private lateinit var postgres: PostgresTestDatabase
    private lateinit var database: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var transactions: TransactionTemplate
    private lateinit var portfolios: PortfolioService
    private lateinit var notices: NoticeService
    private lateinit var faqs: FaqService
    private val storage = mockk<ContentStorage>()

    @BeforeAll
    fun setUp() {
        postgres = PostgresTestDatabase.create("CONTENT", "content_concurrency_it", "db/changelog/content/db.changelog-master.xml")
        database = Database.connect(
            url = postgres.url,
            driver = "org.postgresql.Driver",
            user = postgres.user,
            password = postgres.password,
        )
        context = contentTestContext(DriverManagerDataSource(postgres.url, postgres.user, postgres.password), storage)
        transactions = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))
        portfolios = context.getBean(PortfolioService::class.java)
        notices = context.getBean(NoticeService::class.java)
        faqs = context.getBean(FaqService::class.java)
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        clearMocks(storage)
        every { storage.exists(any()) } returns true
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        justRun { storage.deleteAfterCommit(any()) }
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        if (::postgres.isInitialized) postgres.close()
    }

    @Test
    fun `같은 원본으로 포트폴리오를 동시에 등록하면 매번 하나만 저장되고 나머지는 W0019다`() {
        repeat(ROUNDS) { round ->
            val shared = portfolioKey()

            val outcomes = race(setOf(shared), List(CONCURRENCY) { { portfolios.create(portfolio(image = shared)).id } })

            assertOneWinner(round, outcomes)
            assertThat(count(PortfolioTable)).isEqualTo(round + 1L)
        }
    }

    @Test
    fun `같은 썸네일로 포트폴리오를 동시에 등록하면 매번 하나만 저장되고 나머지는 W0019다`() {
        repeat(ROUNDS) { round ->
            val shared = thumbnailKey()

            val outcomes = race(setOf(shared), List(CONCURRENCY) { { portfolios.create(portfolio(thumbnail = shared)).id } })

            assertOneWinner(round, outcomes)
            assertThat(count(PortfolioTable)).isEqualTo(round + 1L)
        }
    }

    @Test
    fun `같은 이미지로 공지를 동시에 등록하면 매번 하나만 저장되고 나머지는 W0019이며 공지도 남지 않는다`() {
        repeat(ROUNDS) { round ->
            val shared = noticeKey()

            val outcomes = race(setOf(shared), List(CONCURRENCY) { { notices.create(notice(keys = listOf(shared))).id } })

            assertOneWinner(round, outcomes)
            assertThat(count(NoticeTable)).isEqualTo(round + 1L)
            assertThat(count(NoticeImageTable)).isEqualTo(round + 1L)
        }
    }

    @Test
    fun `여러 포트폴리오를 동시에 같은 원본으로 수정하면 매번 하나만 바뀌고 나머지는 W0019이며 그대로다`() {
        repeat(ROUNDS) { round ->
            val shared = portfolioKey()
            val targets = List(CONCURRENCY) { portfolios.create(portfolio()) }

            val outcomes = race(
                setOf(shared),
                targets.map { target -> { portfolios.update(target.id, portfolio("바뀜", shared, target.thumbnailKey)).id } },
            )

            assertOneWinner(round, outcomes)
            val winner = outcomes.firstNotNullOf { it.id }
            targets.forEach { target ->
                val expected = if (target.id == winner) "바뀜" to shared else target.title to target.imageKey
                assertThat(portfolios.get(target.id).let { it.title to it.imageKey }).isEqualTo(expected)
            }
        }
    }

    @Test
    fun `여러 공지를 동시에 같은 이미지로 수정하면 매번 하나만 바뀌고 나머지는 W0019이며 그대로다`() {
        repeat(ROUNDS) { round ->
            val shared = noticeKey()
            val targets = List(CONCURRENCY) { notices.create(notice(keys = listOf(noticeKey()))) }

            val outcomes = race(
                setOf(shared),
                targets.map { target -> { notices.update(target.id, notice("바뀜", listOf(shared))).id } },
            )

            assertOneWinner(round, outcomes)
            val winner = outcomes.firstNotNullOf { it.id }
            targets.forEach { target ->
                val expected = if (target.id == winner) "바뀜" to listOf(shared) else target.title to target.images.map { it.key }
                assertThat(titleAndKeys(target.id)).isEqualTo(expected)
            }
        }
    }

    @Test
    fun `같은 이관 번호의 포트폴리오를 동시에 등록하면 이미지 키가 다르든 같든 모두 같은 항목을 돌려받는다`() {
        repeat(ROUNDS) { round ->
            val image = portfolioKey()
            val different = List(CONCURRENCY) { portfolio(legacyIdx = round * 2) }
            val same = List(CONCURRENCY) { portfolio(image = image, legacyIdx = round * 2 + 1) }

            listOf(different, same).forEach { commands ->
                val outcomes = race(
                    commands.map { it.imageKey }.toSet(),
                    commands.map { command -> { portfolios.create(command).id } },
                )

                assertAllSame(round, outcomes)
            }

            assertThat(count(PortfolioTable)).isEqualTo((round + 1) * 2L)
        }
    }

    @Test
    fun `같은 이관 번호의 공지를 동시에 등록하면 이미지 키가 다르든 같든 모두 같은 글을 돌려받는다`() {
        repeat(ROUNDS) { round ->
            val key = noticeKey()
            val different = List(CONCURRENCY) { notice(keys = listOf(noticeKey()), legacyIdx = round * 2) }
            val same = List(CONCURRENCY) { notice(keys = listOf(key), legacyIdx = round * 2 + 1) }

            listOf(different, same).forEach { commands ->
                val outcomes = race(
                    commands.flatMap { it.imageKeys }.toSet(),
                    commands.map { command -> { notices.create(command).id } },
                )

                assertAllSame(round, outcomes)
            }

            assertThat(count(NoticeTable)).isEqualTo((round + 1) * 2L)
            assertThat(count(NoticeImageTable)).isEqualTo((round + 1) * 2L)
        }
    }

    @Test
    fun `수정 중 그대로 두려던 이미지를 다른 연결의 수정이 빼고 커밋하면 뒤의 수정은 W0021이고 앞 수정의 결과가 남는다`() {
        val kept = noticeKey()
        val added = noticeKey()
        val savedNotice = notices.create(notice(keys = listOf(kept)))
        val saved = portfolios.create(portfolio())
        val change = portfolio("앞 수정")
        val newThumbnail = thumbnailKey()
        whileChecking(added) { notices.update(savedNotice.id, notice("앞 수정")) }
        whileChecking(newThumbnail) { portfolios.update(saved.id, change) }

        val onNotice = outcomeOf { notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, added))).id }
        val onPortfolio = outcomeOf { portfolios.update(saved.id, portfolio("뒤 수정", saved.imageKey, newThumbnail)).id }

        assertThat(listOf(onNotice.failure, onPortfolio.failure)).containsExactly("W0021/409", "W0021/409")
        assertThat(titleAndKeys(savedNotice.id)).isEqualTo("앞 수정" to emptyList<String>())
        assertThat(portfolios.get(saved.id).let { listOf(it.title, it.imageKey, it.thumbnailKey) })
            .containsExactly("앞 수정", change.imageKey, change.thumbnailKey)
    }

    @Test
    fun `이미지를 빼는 수정이 커밋되기 전에 그 이미지를 그대로 두는 수정이 시작돼도 W0021이고 앞 수정의 결과가 남는다`() {
        val kept = noticeKey()
        val savedNotice = notices.create(notice(keys = listOf(kept)))
        val saved = portfolios.create(portfolio())
        val change = portfolio("앞 수정")

        val onNotice = overlap({ notices.update(savedNotice.id, notice("앞 수정")) }) {
            notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, noticeKey()))).id
        }
        val onPortfolio = overlap({ portfolios.update(saved.id, change) }) {
            portfolios.update(saved.id, portfolio("뒤 수정", image = saved.imageKey)).id
        }

        assertThat(listOf(onNotice.failure, onPortfolio.failure)).containsExactly("W0021/409", "W0021/409")
        assertThat(titleAndKeys(savedNotice.id)).isEqualTo("앞 수정" to emptyList<String>())
        assertThat(portfolios.get(saved.id).let { listOf(it.title, it.imageKey, it.thumbnailKey) })
            .containsExactly("앞 수정", change.imageKey, change.thumbnailKey)
    }

    @Test
    fun `수정 확인 중 다른 연결이 항목을 지우고 커밋하면 뒤의 수정은 404이고 되살아나지 않는다`() {
        val kept = noticeKey()
        val added = noticeKey()
        val savedNotice = notices.create(notice(keys = listOf(kept)))
        val saved = portfolios.create(portfolio())
        val newThumbnail = thumbnailKey()
        whileChecking(added) { notices.delete(savedNotice.id) }
        whileChecking(newThumbnail) { portfolios.delete(saved.id) }

        val onNotice = outcomeOf { notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, added))).id }
        val onPortfolio = outcomeOf { portfolios.update(saved.id, portfolio("뒤 수정", saved.imageKey, newThumbnail)).id }

        assertThat(listOf(onNotice.failure, onPortfolio.failure)).containsExactly("W0002/404", "W0001/404")
        assertNothingSaved()
    }

    @Test
    fun `삭제가 커밋되기 전에 같은 항목의 수정이 시작돼도 404이고 되살아나지 않는다`() {
        val kept = noticeKey()
        val savedNotice = notices.create(notice(keys = listOf(kept)))
        val saved = portfolios.create(portfolio())

        val onNotice = overlap({ notices.delete(savedNotice.id) }) {
            notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, noticeKey()))).id
        }
        val onPortfolio = overlap({ portfolios.delete(saved.id) }) {
            portfolios.update(saved.id, portfolio("뒤 수정", image = saved.imageKey)).id
        }

        assertThat(listOf(onNotice.failure, onPortfolio.failure)).containsExactly("W0002/404", "W0001/404")
        assertNothingSaved()
    }

    @Test
    fun `FAQ 순서 변경이 커밋되기 전에 다른 순서 변경이 시작되면 나중 요청의 순서가 온전히 남는다`() {
        val (a, b, c) = List(3) { faqs.create(FaqCommand(category = "MEDIA", question = "질문$it", answer = "답변")).id }

        val later = overlap({ faqs.reorder(listOf(b, a, c)) }) {
            faqs.reorder(listOf(a, c, b))
            a
        }

        assertThat(later.failure).isNull()
        val saved = faqs.getAdminList()
        assertThat(saved.map { it.id }).containsExactly(a, c, b)
        assertThat(saved.map { it.sortOrder }).doesNotHaveDuplicates()
    }

    @Test
    fun `포트폴리오 순서 변경이 커밋되기 전에 다른 순서 변경이 시작되면 나중 요청의 순서가 온전히 남는다`() {
        val (a, b, c) = List(3) { portfolios.create(portfolio("항목$it")).id }
        portfolios.reorder(listOf(a, b, c))

        val later = overlap({ portfolios.reorder(listOf(b, a, c)) }) {
            portfolios.reorder(listOf(a, c, b))
            a
        }

        assertThat(later.failure).isNull()
        val saved = portfolios.getAdminPage(null, null, 0, 10).items
        assertThat(saved.map { it.id }).containsExactly(a, c, b)
        assertThat(saved.map { it.sortOrder }).doesNotHaveDuplicates()
    }

    /** 요청 하나의 결과. 성공이면 돌려받은 ID, 실패면 "코드/HTTP 상태" 또는 예외 이름과 SQLSTATE */
    private data class Outcome(
        val id: UUID?,
        val failure: String?,
    )

    /** 모든 요청이 [gatedKeys] 확인에 이를 때까지 기다렸다가 한꺼번에 저장으로 넘어가게 한다. 요청마다 [gatedKeys] 중 하나를 확인해야 한다 */
    private fun race(gatedKeys: Set<String>, requests: List<() -> UUID>): List<Outcome> {
        val barrier = CyclicBarrier(requests.size)
        every { storage.exists(match { it in gatedKeys }) } answers {
            barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
            true
        }

        return withPool(requests.size) { pool ->
            requests.map { request -> pool.submit(Callable { outcomeOf(request) }) }.map { it.get(RESULT_SECONDS, TimeUnit.SECONDS) }
        }
    }

    /** [first]를 실행한 트랜잭션의 커밋을 미룬 채 다른 스레드에서 [second]를 시작한다. [second]가 잠금을 기다리거나 끝나면 [first]를 커밋한다 */
    private fun overlap(first: () -> Unit, second: () -> UUID): Outcome {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)

        return withPool(2) { pool ->
            try {
                val holder = pool.submit(
                    Callable {
                        transactions.executeWithoutResult {
                            first()
                            held.countDown()
                            release.await(WAIT_SECONDS, TimeUnit.SECONDS)
                        }
                    },
                )
                assertThat(held.await(WAIT_SECONDS, TimeUnit.SECONDS)).describedAs("먼저 시작한 요청의 실행").isTrue()
                val follower = pool.submit(Callable { outcomeOf(second) })
                awaitLockWaitOrDone(follower)
                release.countDown()
                holder.get(RESULT_SECONDS, TimeUnit.SECONDS)
                follower.get(RESULT_SECONDS, TimeUnit.SECONDS)
            } finally {
                release.countDown()
            }
        }
    }

    /** 요청이 끝나거나 이 DB에서 잠금을 기다리는 연결이 보일 때까지 최대 10초 기다린다 */
    private fun awaitLockWaitOrDone(request: Future<*>) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()

        while (!request.isDone && !hasLockWait() && System.nanoTime() < deadline) {
            Thread.sleep(50)
        }
    }

    private fun hasLockWait(): Boolean =
        DriverManager.getConnection(postgres.url, postgres.user, postgres.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(LOCK_WAIT_COUNT).use { rows ->
                    rows.next()
                    rows.getInt(1) > 0
                }
            }
        }

    /** [key]의 업로드를 처음 확인하는 동안 다른 스레드(다른 연결)에서 [other]를 실행해 커밋한다 */
    private fun whileChecking(key: String, other: () -> Unit) {
        var pending = true
        every { storage.exists(key) } answers {
            if (pending) {
                pending = false
                withPool(1) { pool -> pool.submit(Callable { other() }).get(RESULT_SECONDS, TimeUnit.SECONDS) }
            }

            true
        }
    }

    private fun <T> withPool(size: Int, block: (ExecutorService) -> T): T {
        val pool = Executors.newFixedThreadPool(size)

        return try {
            block(pool)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun outcomeOf(request: () -> UUID): Outcome {
        val ids = mutableListOf<UUID>()
        val error: Throwable? = catchThrowable { ids += request() }

        return Outcome(ids.firstOrNull(), error?.let(::describe))
    }

    private fun describe(error: Throwable): String {
        if (error is BusinessException) return "${error.result.code}/${error.httpStatus.value()}"
        val sqlState = generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

        return "${error.javaClass.simpleName}(sqlState=$sqlState)"
    }

    private fun assertOneWinner(round: Int, outcomes: List<Outcome>) {
        assertThat(outcomes.mapNotNull { it.id }).describedAs("${round + 1}회차 성공").hasSize(1)
        assertThat(outcomes.mapNotNull { it.failure })
            .describedAs("${round + 1}회차 실패")
            .hasSize(CONCURRENCY - 1)
            .containsOnly("W0019/409")
    }

    private fun assertAllSame(round: Int, outcomes: List<Outcome>) {
        assertThat(outcomes.mapNotNull { it.failure }).describedAs("${round + 1}회차 실패").isEmpty()
        assertThat(outcomes.mapNotNull { it.id }.distinct()).describedAs("${round + 1}회차 항목").hasSize(1)
    }

    private fun assertNothingSaved() {
        assertThat(listOf(count(NoticeTable), count(NoticeImageTable), count(PortfolioTable))).containsOnly(0L)
    }

    private fun titleAndKeys(noticeId: UUID): Pair<String, List<String>> {
        val saved = notices.get(noticeId)

        return saved.title to saved.images.map { it.key }
    }

    private fun count(table: Table): Long = transaction(database) { table.selectAll().count() }

    private fun portfolioKey() = "portfolio/${UUID.randomUUID()}.webp"

    private fun thumbnailKey() = "portfolio/${UUID.randomUUID()}_thumb.webp"

    private fun noticeKey() = "notice/${UUID.randomUUID()}.webp"

    private fun portfolio(
        title: String = "항목",
        image: String = portfolioKey(),
        thumbnail: String = thumbnailKey(),
        legacyIdx: Int? = null,
    ) = PortfolioCommand(title = title, category = "ETC", imageKey = image, thumbnailKey = thumbnail, legacyIdx = legacyIdx)

    private fun notice(
        title: String = "공지",
        keys: List<String> = emptyList(),
        legacyIdx: Int? = null,
    ) = NoticeCommand(title = title, body = "본문", imageKeys = keys, legacyIdx = legacyIdx)

    private companion object {

        const val ROUNDS = 10
        const val CONCURRENCY = 8
        const val WAIT_SECONDS = 30L
        const val RESULT_SECONDS = 60L
        const val LOCK_WAIT_COUNT = "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()"
    }
}
