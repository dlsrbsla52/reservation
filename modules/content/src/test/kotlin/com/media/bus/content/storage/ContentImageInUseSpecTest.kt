package com.media.bus.content.storage

import com.media.bus.common.test.FakeDeleteS3
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.repository.ContentImageRepository
import com.media.bus.content.service.NoticeService
import com.media.bus.content.service.PortfolioService
import com.media.bus.content.service.create
import com.media.bus.content.support.contentTestContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.*

/** 글이 쓰는 이미지를 커밋 뒤 삭제에서 빼는지 H2와 가짜 S3로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("쓰는 이미지를 남기는 삭제")
class ContentImageInUseSpecTest {

    private lateinit var database: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var repository: ContentImageRepository
    private lateinit var portfolios: PortfolioService
    private lateinit var notices: NoticeService
    private val s3 = FakeDeleteS3()
    private val images = HookedImages { repository }
    private val storage = ContentStorage(
        ContentStorageProperties(
            endpoint = s3.url,
            region = "us-east-1",
            bucket = "test-images",
            accessKey = "test-access-key",
            secretKey = "test-secret-key",
            publicBaseUrl = "https://img.example.test",
            pathStyle = true,
            allowDefaultCredentials = false,
            apiCallTimeout = Duration.ofSeconds(10),
            apiCallAttemptTimeout = Duration.ofSeconds(5),
        ),
        images,
    )

    @BeforeAll
    fun setUp() {
        database = ContentTestDatabase.connect(DATABASE_NAME)
        context = contentTestContext(DriverManagerDataSource("jdbc:h2:mem:$DATABASE_NAME;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "", ""), storage)
        repository = context.getBean(ContentImageRepository::class.java)
        portfolios = context.getBean(PortfolioService::class.java)
        notices = context.getBean(NoticeService::class.java)
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        images.beforeCheck = {}
        s3.reset()
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        s3.close()
    }

    @Test
    fun `포트폴리오의 원본과 썸네일, 공지의 이미지로 쓰이는 키만 돌려준다`() {
        val portfolio = portfolios.create(portfolio())
        val (first, second) = List(2) { noticeKey() }
        notices.create(notice(first, second))

        val used = repository.findInUse(
            listOf(portfolio.imageKey, portfolio.thumbnailKey, first, portfolioKey(), thumbnailKey(), noticeKey()),
        )

        assertThat(used).containsExactlyInAnyOrder(portfolio.imageKey, portfolio.thumbnailKey, first)
        assertThat(repository.findInUse(listOf(portfolio.thumbnailKey))).containsExactly(portfolio.thumbnailKey)
        assertThat(repository.findInUse(listOf(second))).containsExactly(second)
    }

    @Test
    fun `원본과 썸네일이 같은 키면 그 키 하나를 돌려준다`() {
        val shared = portfolioKey()
        portfolios.create(portfolio(image = shared, thumbnail = shared))

        assertThat(repository.findInUse(listOf(shared, portfolioKey()))).containsExactly(shared)
    }

    @Test
    fun `쓰지 않는 키나 빈 목록은 빈 집합을 돌려준다`() {
        portfolios.create(portfolio())
        notices.create(notice(noticeKey()))

        assertThat(repository.findInUse(listOf(portfolioKey(), noticeKey()))).isEmpty()
        assertThat(repository.findInUse(emptyList())).isEmpty()
    }

    @Test
    fun `숨긴 글이 쓰는 키도 쓰이는 것으로 본다`() {
        val portfolio = portfolios.create(portfolio().copy(visible = false))
        val key = noticeKey()
        notices.create(notice(key).copy(visible = false))

        assertThat(repository.findInUse(listOf(portfolio.imageKey, portfolio.thumbnailKey, key, noticeKey())))
            .containsExactlyInAnyOrder(portfolio.imageKey, portfolio.thumbnailKey, key)
    }

    @Test
    fun `글이 쓰는 이미지는 트랜잭션 밖에서도 커밋 뒤에도 지우지 않고 쓰지 않는 이미지만 지운다`() {
        val used = portfolios.create(portfolio())
        val (outside, inside) = List(2) { portfolioKey() }

        storage.deleteAfterCommit(listOf(used.imageKey, outside))
        assertThat(s3.nextDelete()).containsExactly(outside)

        TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult {
            storage.deleteAfterCommit(listOf(inside, used.thumbnailKey))
        }
        assertThat(s3.nextDelete()).containsExactly(inside)
        assertThat(s3.deleted).hasSize(2)
    }

    @Test
    fun `공지에서 뺀 이미지를 지우기 전에 다른 공지가 쓰면 그 이미지는 지우지 않는다`() {
        val (reused, dropped) = List(2) { noticeKey() }
        val first = notices.create(notice(reused, dropped))
        images.beforeCheck = { notices.create(notice(reused)) }

        notices.update(first.id, notice())

        assertThat(s3.nextDelete()).containsExactly(dropped)
        assertThat(s3.deleted).hasSize(1)
        assertThat(repository.isInUse(listOf(reused), exceptNoticeId = first.id)).isTrue()
    }

    @Test
    fun `포트폴리오에서 뺀 이미지를 지우기 전에 다른 포트폴리오가 쓰면 그 이미지는 지우지 않는다`() {
        val first = portfolios.create(portfolio())
        images.beforeCheck = { portfolios.create(portfolio(image = first.imageKey)) }

        portfolios.update(first.id, portfolio())

        assertThat(s3.nextDelete()).containsExactly(first.thumbnailKey)
        assertThat(s3.deleted).hasSize(1)
        assertThat(repository.isInUse(listOf(first.imageKey), exceptPortfolioId = first.id)).isTrue()
    }

    /** 삭제 스레드가 사용 여부를 확인하기 직전에 [beforeCheck]를 실행하고 실제 저장소로 확인한다 */
    private class HookedImages(
        private val actual: () -> ContentImageRepository,
    ) : ContentImageRepository() {

        @Volatile
        var beforeCheck: () -> Unit = {}

        override fun findInUse(keys: Collection<String>): Set<String> {
            beforeCheck()

            return actual().findInUse(keys)
        }
    }

    private fun portfolioKey() = "portfolio/${UUID.randomUUID()}.webp"

    private fun thumbnailKey() = "portfolio/${UUID.randomUUID()}_thumb.webp"

    private fun noticeKey() = "notice/${UUID.randomUUID()}.webp"

    private fun portfolio(image: String = portfolioKey(), thumbnail: String = thumbnailKey()) =
        PortfolioCommand(title = "항목", category = "ETC", imageKey = image, thumbnailKey = thumbnail)

    private fun notice(vararg keys: String) = NoticeCommand(title = "공지", body = "본문", imageKeys = keys.toList())

    private companion object {

        const val DATABASE_NAME = "content-image-in-use-spec"
    }
}
