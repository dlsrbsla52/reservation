package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.NoticeView
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.dto.PortfolioView
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.repository.ContentImageRepository
import com.media.bus.content.repository.NoticeRepository
import com.media.bus.content.repository.PortfolioRepository
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.contentTestContext
import io.mockk.clearMocks
import io.mockk.every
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
import org.junit.jupiter.api.assertThrows
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.SQLException
import java.util.*

/** 이미지 키 소유권과 겹친 등록·수정의 결과를 H2에서 확인한다. 겹친 요청은 저장소 확인 응답 안에서 다른 요청을 커밋해 만든다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("이미지 키 소유권과 겹친 요청")
class ImageKeyOwnershipSpecTest {

    private lateinit var database: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var portfolios: PortfolioService
    private lateinit var notices: NoticeService
    private val storage = mockk<ContentStorage>()
    private val deletedKeys = mutableListOf<String>()

    @BeforeAll
    fun setUp() {
        database = ContentTestDatabase.connect(DATABASE_NAME)
        transaction(database) {
            exec("ALTER TABLE content.portfolio ADD CONSTRAINT ck_test_portfolio_title CHECK (title <> '$REJECTED_TITLE')")
            exec("ALTER TABLE content.notice ADD CONSTRAINT ck_test_notice_title CHECK (title <> '$REJECTED_TITLE')")
        }
        context = contentTestContext(DriverManagerDataSource("jdbc:h2:mem:$DATABASE_NAME;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "", ""), storage)
        portfolios = context.getBean(PortfolioService::class.java)
        notices = context.getBean(NoticeService::class.java)
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        clearMocks(storage)
        deletedKeys.clear()
        every { storage.exists(any()) } returns true
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        every { storage.deleteAfterCommit(any()) } answers { deletedKeys += firstArg<Collection<String>>() }
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
    }

    @Test
    fun `사전 검사가 상대를 보지 못해도 같은 원본이나 같은 썸네일로 포트폴리오를 등록하면 W0019이고 저장되지 않는다`() {
        val blind = portfolioServiceWith(BlindImages())
        val saved = portfolios.create(portfolio())

        assertRejected("W0019/409") { blind.create(portfolio(image = saved.imageKey)) }
        assertRejected("W0019/409") { blind.create(portfolio(thumbnail = saved.thumbnailKey)) }

        assertThat(count(PortfolioTable)).isEqualTo(1)
    }

    @Test
    fun `사전 검사가 상대를 보지 못해도 포트폴리오를 다른 항목의 원본이나 썸네일로 수정하면 W0019이고 그대로다`() {
        val blind = portfolioServiceWith(BlindImages())
        val saved = portfolios.create(portfolio())
        val target = portfolios.create(portfolio("그대로"))

        assertRejected("W0019/409") { blind.update(target.id, portfolio(image = saved.imageKey, thumbnail = target.thumbnailKey)) }
        assertRejected("W0019/409") { blind.update(target.id, portfolio(image = target.imageKey, thumbnail = saved.thumbnailKey)) }

        assertPortfolio(target.id, "그대로", target.imageKey, target.thumbnailKey)
    }

    @Test
    fun `사전 검사가 상대를 보지 못해도 다른 공지의 이미지로 공지를 등록하면 W0019이고 공지도 이미지도 남지 않는다`() {
        val blind = noticeServiceWith(BlindImages())
        val shared = noticeKey()
        notices.create(notice(keys = listOf(shared)))

        assertRejected("W0019/409") { blind.create(notice(keys = listOf(noticeKey(), shared))) }

        assertThat(count(NoticeTable)).isEqualTo(1)
        assertThat(count(NoticeImageTable)).isEqualTo(1)
    }

    @Test
    fun `사전 검사가 상대를 보지 못해도 공지를 다른 공지의 이미지로 수정하면 W0019이고 그대로다`() {
        val blind = noticeServiceWith(BlindImages())
        val shared = noticeKey()
        val own = noticeKey()
        notices.create(notice(keys = listOf(shared)))
        val target = notices.create(notice("그대로", listOf(own)))

        assertRejected("W0019/409") { blind.update(target.id, notice("바뀜", listOf(own, shared))) }

        assertNotice(target.id, "그대로", own)
    }

    @Test
    fun `이미지를 확인하는 동안 다른 요청이 같은 키로 먼저 등록하면 이관 번호가 없는 등록은 W0019다`() {
        val image = portfolioKey()
        val shared = noticeKey()
        whileChecking(image) { portfolios.create(portfolio("먼저", image = image)) }
        whileChecking(shared) { notices.create(notice("먼저", listOf(shared))) }

        assertRejected("W0019/409") { portfolios.create(portfolio("나중", image = image)) }
        assertRejected("W0019/409") { notices.create(notice("나중", listOf(shared))) }

        assertThat(count(PortfolioTable)).isEqualTo(1)
        assertThat(count(NoticeTable)).isEqualTo(1)
    }

    @Test
    fun `이관 번호가 있어도 그 번호의 항목이 없으면 이미 쓰는 이미지의 등록은 W0019다`() {
        val savedPortfolio = portfolios.create(portfolio())
        val shared = noticeKey()
        notices.create(notice(keys = listOf(shared)))

        assertRejected("W0019/409") { portfolios.create(portfolio(image = savedPortfolio.imageKey, legacyIdx = 7)) }
        assertRejected("W0019/409") { notices.create(notice(keys = listOf(shared), legacyIdx = 7)) }
        assertRejected("W0019/409") {
            portfolioServiceWith(BlindImages()).create(portfolio(image = savedPortfolio.imageKey, legacyIdx = 7))
        }
        assertRejected("W0019/409") { noticeServiceWith(BlindImages()).create(notice(keys = listOf(shared), legacyIdx = 7)) }
    }

    @Test
    fun `한 항목의 원본을 다른 항목의 썸네일로, 썸네일을 원본으로 쓰면 등록도 수정도 W0019다`() {
        val saved = portfolios.create(portfolio())
        val target = portfolios.create(portfolio("그대로"))

        assertRejected("W0019/409") { portfolios.create(portfolio(thumbnail = saved.imageKey)) }
        assertRejected("W0019/409") { portfolios.create(portfolio(image = saved.thumbnailKey)) }
        assertRejected("W0019/409") { portfolios.update(target.id, portfolio(image = target.imageKey, thumbnail = saved.imageKey)) }
        assertRejected("W0019/409") { portfolios.update(target.id, portfolio(image = saved.thumbnailKey, thumbnail = target.thumbnailKey)) }

        assertThat(count(PortfolioTable)).isEqualTo(2)
        assertPortfolio(target.id, "그대로", target.imageKey, target.thumbnailKey)
    }

    @Test
    fun `같은 이관 번호의 포트폴리오가 먼저 저장되면 이미지 키가 다르든 같든 먼저 저장된 항목을 돌려준다`() {
        val blind = portfolioServiceWith(BlindImages())

        listOf(portfolios to false, portfolios to true, blind to false, blind to true).forEachIndexed { index, (service, sameKeys) ->
            val later = portfolio("나중", legacyIdx = index)
            val earlier = if (sameKeys) later.copy(title = "먼저") else portfolio("먼저", legacyIdx = index)
            val winners = mutableListOf<PortfolioView>()
            whileChecking(later.imageKey) { winners += portfolios.create(earlier) }

            val result = service.create(later)

            assertThat(result.id).describedAs("${index + 1}번째").isEqualTo(winners.single().id)
            assertThat(result.title).isEqualTo("먼저")
            assertThat(result.imageKey).isEqualTo(earlier.imageKey)
            assertThat(count(PortfolioTable)).isEqualTo(index + 1L)
        }
    }

    @Test
    fun `같은 이관 번호의 공지가 먼저 저장되면 이미지 키가 다르든 같든 먼저 저장된 글을 돌려준다`() {
        val blind = noticeServiceWith(BlindImages())

        listOf(notices to false, notices to true, blind to false, blind to true).forEachIndexed { index, (service, sameKeys) ->
            val key = noticeKey()
            val earlierKey = if (sameKeys) key else noticeKey()
            val winners = mutableListOf<NoticeView>()
            whileChecking(key) { winners += notices.create(notice("먼저", listOf(earlierKey), legacyIdx = index)) }

            val result = service.create(notice("나중", listOf(key), legacyIdx = index))

            assertThat(result.id).describedAs("${index + 1}번째").isEqualTo(winners.single().id)
            assertThat(result.title).isEqualTo("먼저")
            assertThat(result.images.map { it.key }).containsExactly(earlierKey)
            assertThat(count(NoticeTable)).isEqualTo(index + 1L)
            assertThat(count(NoticeImageTable)).isEqualTo(index + 1L)
        }
    }

    @Test
    fun `같은 이관 번호의 항목이 먼저 저장됐어도 중복이 아닌 이유로 실패한 등록은 원래 예외를 그대로 던진다`() {
        val failure = IllegalStateException("테스트가 만든 실패")
        val laterPortfolio = portfolio("나중", legacyIdx = 1)
        val laterNotice = notice("나중", listOf(noticeKey()), legacyIdx = 1)
        whileChecking(laterPortfolio.imageKey) { portfolios.create(portfolio("먼저", legacyIdx = 1)) }
        whileChecking(laterNotice.imageKeys.first()) { notices.create(notice("먼저", legacyIdx = 1)) }

        val onPortfolio = catchThrowable { portfolioServiceWith(FailingImages(failure)).create(laterPortfolio) }
        val onNotice = catchThrowable { noticeServiceWith(FailingImages(failure)).create(laterNotice) }

        assertThat(onPortfolio).isSameAs(failure)
        assertThat(onNotice).isSameAs(failure)
        assertThat(count(PortfolioTable)).isEqualTo(1)
        assertThat(count(NoticeTable)).isEqualTo(1)
    }

    @Test
    fun `같은 이관 번호의 항목이 먼저 저장됐어도 유니크 위반이 아닌 DB 오류로 실패한 등록은 그 오류를 그대로 던진다`() {
        val laterPortfolio = portfolio(REJECTED_TITLE, legacyIdx = 1)
        val laterNotice = notice(REJECTED_TITLE, listOf(noticeKey()), legacyIdx = 1)
        whileChecking(laterPortfolio.imageKey) { portfolios.create(portfolio("먼저", legacyIdx = 1)) }
        whileChecking(laterNotice.imageKeys.first()) { notices.create(notice("먼저", legacyIdx = 1)) }

        val onPortfolio = catchThrowable { portfolios.create(laterPortfolio) }
        val onNotice = catchThrowable { notices.create(laterNotice) }

        assertThat(sqlStateOf(onPortfolio)).isEqualTo(H2_CHECK_VIOLATION)
        assertThat(sqlStateOf(onNotice)).isEqualTo(H2_CHECK_VIOLATION)
        assertThat(count(PortfolioTable)).isEqualTo(1)
        assertThat(count(NoticeTable)).isEqualTo(1)
    }

    @Test
    fun `공지 수정 중 그대로 두려던 이미지가 다른 수정에서 빠지면 W0021이고 앞 수정의 결과가 남는다`() {
        val kept = noticeKey()
        val added = noticeKey()
        val created = notices.create(notice("처음", listOf(kept)))
        whileChecking(added) { notices.update(created.id, notice("앞 수정")) }

        assertRejected("W0021/409") { notices.update(created.id, notice("뒤 수정", listOf(kept, added))) }

        assertNotice(created.id, "앞 수정")
        assertThat(count(NoticeImageTable)).isZero()
    }

    @Test
    fun `포트폴리오 수정 중 그대로 두려던 원본이나 썸네일이 다른 수정에서 빠지면 W0021이고 앞 수정의 결과가 남는다`() {
        val first = portfolios.create(portfolio())
        val second = portfolios.create(portfolio())
        val firstChange = portfolio("앞 수정", thumbnail = first.thumbnailKey)
        val secondChange = portfolio("앞 수정", image = second.imageKey)
        val newThumbnail = thumbnailKey()
        val newImage = portfolioKey()
        whileChecking(newThumbnail) { portfolios.update(first.id, firstChange) }
        whileChecking(newImage) { portfolios.update(second.id, secondChange) }

        assertRejected("W0021/409") { portfolios.update(first.id, portfolio("뒤 수정", first.imageKey, newThumbnail)) }
        assertRejected("W0021/409") { portfolios.update(second.id, portfolio("뒤 수정", newImage, second.thumbnailKey)) }

        assertPortfolio(first.id, "앞 수정", firstChange.imageKey, firstChange.thumbnailKey)
        assertPortfolio(second.id, "앞 수정", secondChange.imageKey, secondChange.thumbnailKey)
    }

    @Test
    fun `수정 중 다른 요청이 이미지를 그대로 두고 제목만 바꿨으면 뒤의 수정은 성공한다`() {
        val kept = noticeKey()
        val added = noticeKey()
        val newThumbnail = thumbnailKey()
        val savedNotice = notices.create(notice("처음", listOf(kept)))
        val saved = portfolios.create(portfolio("처음"))
        whileChecking(added) { notices.update(savedNotice.id, notice("앞 수정", listOf(kept))) }
        whileChecking(newThumbnail) { portfolios.update(saved.id, portfolio("앞 수정", saved.imageKey, saved.thumbnailKey)) }

        notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, added)))
        portfolios.update(saved.id, portfolio("뒤 수정", saved.imageKey, newThumbnail))

        assertNotice(savedNotice.id, "뒤 수정", kept, added)
        assertPortfolio(saved.id, "뒤 수정", saved.imageKey, newThumbnail)
    }

    @Test
    fun `수정 중 다른 요청이 항목을 지우면 뒤의 수정은 404이고 되살아나지 않는다`() {
        val kept = noticeKey()
        val added = noticeKey()
        val newThumbnail = thumbnailKey()
        val savedNotice = notices.create(notice(keys = listOf(kept)))
        val saved = portfolios.create(portfolio())
        whileChecking(added) { notices.delete(savedNotice.id) }
        whileChecking(newThumbnail) { portfolios.delete(saved.id) }

        assertRejected("W0002/404") { notices.update(savedNotice.id, notice("뒤 수정", listOf(kept, added))) }
        assertRejected("W0001/404") { portfolios.update(saved.id, portfolio("뒤 수정", saved.imageKey, newThumbnail)) }

        assertThat(count(NoticeTable)).isZero()
        assertThat(count(NoticeImageTable)).isZero()
        assertThat(count(PortfolioTable)).isZero()
    }

    @Test
    fun `공지는 자기 이미지의 순서를 바꿔 수정할 수 있고 어떤 이미지도 지우지 않는다`() {
        val (first, second, third) = List(3) { noticeKey() }
        val created = notices.create(notice("처음", listOf(first, second, third)))

        notices.update(created.id, notice("순서 변경", listOf(third, first, second)))

        assertNotice(created.id, "순서 변경", third, first, second)
        assertThat(deletedKeys).isEmpty()
    }

    @Test
    fun `포트폴리오는 자기 원본과 썸네일을 맞바꾸거나 한 키를 두 칸에 쓸 수 있고 쓰는 이미지를 지우지 않는다`() {
        val created = portfolios.create(portfolio("처음"))
        val (image, thumbnail) = created.imageKey to created.thumbnailKey

        portfolios.update(created.id, portfolio("맞바꿈", thumbnail, image))
        assertPortfolio(created.id, "맞바꿈", thumbnail, image)
        assertThat(deletedKeys).isEmpty()

        portfolios.update(created.id, portfolio("한 키", image, image))
        assertPortfolio(created.id, "한 키", image, image)
        assertThat(deletedKeys).containsExactly(thumbnail)

        val single = portfolioKey()
        val another = portfolios.create(portfolio("처음부터 한 키", single, single))
        assertPortfolio(another.id, "처음부터 한 키", single, single)
    }

    /** 다른 행이 쓰는 키를 항상 보지 못하는 사전 검사 */
    private class BlindImages : ContentImageRepository() {

        override fun isInUse(
            keys: Collection<String>,
            exceptPortfolioId: UUID?,
            exceptNoticeId: UUID?,
        ): Boolean = false
    }

    /** 정해 둔 예외로 항상 실패하는 사전 검사 */
    private class FailingImages(
        private val failure: RuntimeException,
    ) : ContentImageRepository() {

        override fun isInUse(
            keys: Collection<String>,
            exceptPortfolioId: UUID?,
            exceptNoticeId: UUID?,
        ): Boolean = throw failure
    }

    private fun portfolioServiceWith(images: ContentImageRepository): PortfolioService {
        val repository = PortfolioRepository()

        return PortfolioService(
            repository,
            ContentImageService(storage),
            transactional(PortfolioWriter(repository, images, storage)),
            storage,
        )
    }

    private fun noticeServiceWith(images: ContentImageRepository): NoticeService {
        val repository = NoticeRepository()

        return NoticeService(
            repository,
            ContentImageService(storage),
            transactional(NoticeWriter(repository, images, storage)),
            storage,
        )
    }

    /** 직접 만든 객체를 컨텍스트의 빈처럼 트랜잭션 프록시로 감싼다 */
    private inline fun <reified T : Any> transactional(target: T): T =
        context.autowireCapableBeanFactory.initializeBean(target, "test-${UUID.randomUUID()}") as T

    /** [key]의 업로드를 처음 확인하는 동안 다른 요청 [other]를 실행해 커밋한다 */
    private fun whileChecking(key: String, other: () -> Unit) {
        var pending = true
        every { storage.exists(key) } answers {
            if (pending) {
                pending = false
                other()
            }

            true
        }
    }

    private fun assertRejected(expected: String, request: () -> Unit) {
        val error = assertThrows<BusinessException> { request() }

        assertThat("${error.result.code}/${error.httpStatus.value()}").isEqualTo(expected)
    }

    private fun assertPortfolio(
        id: UUID,
        title: String,
        imageKey: String,
        thumbnailKey: String,
    ) {
        val saved = portfolios.get(id)

        assertThat(listOf(saved.title, saved.imageKey, saved.thumbnailKey)).containsExactly(title, imageKey, thumbnailKey)
    }

    private fun assertNotice(
        id: UUID,
        title: String,
        vararg keys: String,
    ) {
        val saved = notices.get(id)

        assertThat(saved.title).isEqualTo(title)
        assertThat(saved.images.map { it.key }).isEqualTo(keys.toList())
    }

    private fun sqlStateOf(error: Throwable?): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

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

        const val DATABASE_NAME = "image-key-ownership-spec"
        const val REJECTED_TITLE = "거절할 제목"
        const val H2_CHECK_VIOLATION = "23513"
    }
}
