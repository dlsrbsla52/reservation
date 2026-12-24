package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.FaqCommand
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.NoticeSummaryView
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.guard.InquiryRateLimiter
import com.media.bus.content.repository.ContentImageRepository
import com.media.bus.content.repository.FaqRepository
import com.media.bus.content.repository.InquiryRepository
import com.media.bus.content.repository.NoticeRepository
import com.media.bus.content.repository.PortfolioRepository
import com.media.bus.content.storage.ContentStorage
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.time.OffsetDateTime
import java.util.*

/** 콘텐츠 서비스의 삭제·검색·페이지 검증·순서 변경 동작을 고정한다 */
@DisplayName("콘텐츠 서비스의 기존 동작")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContentServiceGapTest {

    private lateinit var database: Database
    private val storage = mockk<ContentStorage>()
    private val contentImageRepository = ContentImageRepository()
    private val contentImageService = ContentImageService(storage)
    private val portfolioRepository = PortfolioRepository()
    private val portfolioWriter = PortfolioWriter(portfolioRepository, contentImageRepository, storage)
    private val portfolioService = PortfolioService(portfolioRepository, contentImageService, portfolioWriter, storage)
    private val noticeRepository = NoticeRepository()
    private val noticeWriter = NoticeWriter(noticeRepository, contentImageRepository, storage)
    private val noticeService = NoticeService(noticeRepository, contentImageService, noticeWriter, storage)
    private val faqService = FaqService(FaqRepository())
    private val inquiryService = InquiryService(InquiryRepository(), mockk<InquiryRateLimiter>())

    @BeforeAll
    fun setup() {
        database = ContentTestDatabase.connect("content-service-gap")
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        clearMocks(storage)
        every { storage.exists(any()) } returns true
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        justRun { storage.deleteAfterCommit(any()) }
    }

    @Test
    fun `공지를 삭제하면 그 공지의 이미지 행만 사라지고 이미지 키를 커밋 후 삭제 대상으로 넘긴다`() {
        transaction(database) {
            val first = noticeKey()
            val second = noticeKey()
            val kept = noticeKey()
            val deleted = noticeService.create(notice("지울 글", imageKeys = listOf(first, second)))
            noticeService.create(notice("남는 글", imageKeys = listOf(kept)))

            noticeService.delete(deleted.id)

            verify(exactly = 1) { storage.deleteAfterCommit(listOf(first, second)) }
            assertThat(NoticeImageTable.selectAll().map { it[NoticeImageTable.imageKey] }).containsExactly(kept)
            assertThat(noticeService.getAdminPage(null, null, 0, 10).items.map { it.title }).containsExactly("남는 글")
            assertRejected("W0002", HttpStatus.NOT_FOUND) { noticeService.get(deleted.id) }
        }
    }

    @Test
    fun `없는 공지를 삭제하면 404이고 저장소 삭제를 요청하지 않는다`() {
        transaction(database) {
            assertRejected("W0002", HttpStatus.NOT_FOUND) { noticeService.delete(UUID.randomUUID()) }

            verify(exactly = 0) { storage.deleteAfterCommit(any()) }
        }
    }

    @Test
    fun `FAQ를 삭제하면 목록에서 사라지고 없는 FAQ 삭제는 404다`() {
        transaction(database) {
            val deleted = faqService.create(FaqCommand("MEDIA", "Q1", "A1"))
            faqService.create(FaqCommand("MEDIA", "Q2", "A2"))

            faqService.delete(deleted.id)

            assertThat(faqService.getAdminList().map { it.question }).containsExactly("Q2")
            assertRejected("W0003", HttpStatus.NOT_FOUND) { faqService.delete(deleted.id) }
            assertRejected("W0003", HttpStatus.NOT_FOUND) { faqService.delete(UUID.randomUUID()) }
        }
    }

    @Test
    fun `숨긴 포트폴리오는 공개 상세에서 404이고 관리자 상세에서는 보인다`() {
        transaction(database) {
            val hidden = portfolioService.create(portfolio("숨김", visible = false))

            assertRejected("W0001", HttpStatus.NOT_FOUND) { portfolioService.getPublic(hidden.id) }
            assertThat(portfolioService.get(hidden.id).title).isEqualTo("숨김")
        }
    }

    @Test
    fun `FAQ 순서 변경은 ID가 빠지거나 모르는 값이거나 중복이면 거절하고 순서를 그대로 둔다`() {
        transaction(database) {
            val a = faqService.create(FaqCommand("MEDIA", "Q1", "A1")).id
            val b = faqService.create(FaqCommand("MEDIA", "Q2", "A2")).id

            listOf(
                listOf(b),
                listOf(b, UUID.randomUUID()),
                listOf(b, a, UUID.randomUUID()),
                listOf(b, b),
                listOf(b, a, b),
            ).forEach { ids ->
                assertRejected("W0012", HttpStatus.BAD_REQUEST) { faqService.reorder(ids) }
            }

            assertThat(faqService.getAdminList().map { it.question }).containsExactly("Q1", "Q2")
        }
    }

    @Test
    fun `포트폴리오 검색어의 퍼센트와 밑줄과 역슬래시는 글자 그대로 찾는다`() {
        transaction(database) {
            SPECIAL_CHARACTERS.forEach { portfolioService.create(portfolio("광고${it}사례")) }
            portfolioService.create(portfolio("광고 일반 사례"))

            SPECIAL_CHARACTERS.forEach { keyword ->
                listOf(
                    portfolioService.getPublicPage(null, keyword, 0, 10),
                    portfolioService.getAdminPage(null, keyword, 0, 10),
                ).forEach { page ->
                    assertThat(page.items.map { it.title }).containsExactly("광고${keyword}사례")
                    assertThat(page.totalCnt).isEqualTo(1)
                }
            }
        }
    }

    @Test
    fun `공지 제목 검색어의 퍼센트와 밑줄과 역슬래시는 글자 그대로 찾는다`() {
        transaction(database) {
            SPECIAL_CHARACTERS.forEach { noticeService.create(notice("행사${it}소식")) }
            noticeService.create(notice("행사 일반 소식"))

            SPECIAL_CHARACTERS.forEach { keyword -> assertNoticeFound(keyword, "TITLE", "행사${keyword}소식") }
        }
    }

    @Test
    fun `공지 본문 검색어의 퍼센트와 밑줄과 역슬래시는 글자 그대로 찾는다`() {
        transaction(database) {
            SPECIAL_CHARACTERS.forEachIndexed { index, character -> noticeService.create(notice("글$index", body = "본문${character}내용")) }
            noticeService.create(notice("일반 글", body = "본문 일반 내용"))

            SPECIAL_CHARACTERS.forEachIndexed { index, keyword -> assertNoticeFound(keyword, "BODY", "글$index") }
        }
    }

    @Test
    fun `포트폴리오 목록은 잘못된 페이지 요청과 101자 검색어를 거절한다`() {
        transaction(database) {
            INVALID_PAGES.forEach { (page, size) ->
                assertInvalidPage { portfolioService.getPublicPage(null, null, page, size) }
                assertInvalidPage { portfolioService.getAdminPage(null, null, page, size) }
            }

            assertInvalidPage { portfolioService.getPublicPage(null, TOO_LONG_KEYWORD, 0, 10) }
            assertInvalidPage { portfolioService.getAdminPage(null, TOO_LONG_KEYWORD, 0, 10) }
        }
    }

    @Test
    fun `공지 목록은 잘못된 페이지 요청과 101자 검색어를 거절한다`() {
        transaction(database) {
            INVALID_PAGES.forEach { (page, size) ->
                assertInvalidPage { noticeService.getPublicPage(null, null, page, size) }
                assertInvalidPage { noticeService.getAdminPage(null, null, page, size) }
            }

            assertInvalidPage { noticeService.getPublicPage(TOO_LONG_KEYWORD, null, 0, 10) }
            assertInvalidPage { noticeService.getAdminPage(TOO_LONG_KEYWORD, null, 0, 10) }
        }
    }

    @Test
    fun `문의 목록은 잘못된 페이지 요청을 거절한다`() {
        transaction(database) {
            INVALID_PAGES.forEach { (page, size) ->
                assertInvalidPage { inquiryService.getAdminPage(null, page, size) }
            }
        }
    }

    @Test
    fun `공지 목록 요약은 저장한 여섯 필드를 그대로 담는다`() {
        val publishedAt = OffsetDateTime.parse("2026-04-14T10:00:00+09:00")
        val id = transaction(database) {
            noticeService.create(
                NoticeCommand(
                    title = "요약 글",
                    body = "본문",
                    pinned = true,
                    visible = false,
                    publishedAt = publishedAt,
                    legacyViewCount = 116,
                ),
            ).id
        }

        val summary = transaction(database) { noticeService.getAdminPage(null, null, 0, 10).items.single() }

        assertThat(summary.publishedAt).isEqualTo(publishedAt)
        assertThat(summary.copy(publishedAt = publishedAt)).isEqualTo(
            NoticeSummaryView(
                id = id,
                title = "요약 글",
                pinned = true,
                visible = false,
                viewCount = 116,
                publishedAt = publishedAt,
            ),
        )
    }

    private fun assertRejected(
        code: String,
        status: HttpStatus,
        call: () -> Unit,
    ) {
        val ex = assertThrows<BusinessException> { call() }
        assertThat(ex.result.code).isEqualTo(code)
        assertThat(ex.httpStatus).isEqualTo(status)
    }

    private fun assertInvalidPage(call: () -> Unit) = assertRejected("W0005", HttpStatus.BAD_REQUEST, call)

    private fun assertNoticeFound(
        keyword: String,
        searchType: String,
        title: String,
    ) {
        listOf(
            noticeService.getPublicPage(keyword, searchType, 0, 10),
            noticeService.getAdminPage(keyword, searchType, 0, 10),
        ).forEach { page ->
            assertThat(page.items.map { it.title }).containsExactly(title)
            assertThat(page.totalCnt).isEqualTo(1)
        }
    }

    private fun noticeKey() = "notice/${UUID.randomUUID()}.webp"

    private fun notice(
        title: String,
        body: String = "본문",
        imageKeys: List<String> = emptyList(),
    ) = NoticeCommand(title = title, body = body, imageKeys = imageKeys)

    private fun portfolio(title: String, visible: Boolean = true) = PortfolioCommand(
        title = title,
        category = "HOSPITAL",
        imageKey = "portfolio/${UUID.randomUUID()}.webp",
        thumbnailKey = "portfolio/${UUID.randomUUID()}_thumb.webp",
        visible = visible,
    )

    companion object {

        private val SPECIAL_CHARACTERS = listOf("%", "_", "\\")

        private val INVALID_PAGES = listOf(-1 to 10, 0 to 0, 0 to 101)

        private val TOO_LONG_KEYWORD = "가".repeat(101)
    }
}
