package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.result.ContentResult
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.contentTestContext
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.*

/** 저장소 호출이 트랜잭션 안팎 어디에서 일어나는지 고정한다 */
@DisplayName("콘텐츠 쓰기의 트랜잭션 경계")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContentTransactionBoundaryTest {

    private lateinit var database: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var portfolioService: PortfolioService
    private lateinit var noticeService: NoticeService
    private val storage = mockk<ContentStorage>()
    private val existsInTransaction = mutableListOf<Boolean>()
    private val deleteInTransaction = mutableListOf<Boolean>()

    @BeforeAll
    fun setup() {
        database = ContentTestDatabase.connect(DATABASE_NAME)
        context = contentTestContext(
            DriverManagerDataSource("jdbc:h2:mem:$DATABASE_NAME;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"),
            storage,
        )
        portfolioService = context.getBean(PortfolioService::class.java)
        noticeService = context.getBean(NoticeService::class.java)
    }

    @AfterAll
    fun close() {
        context.close()
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        clearMocks(storage)
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        every { storage.exists(any()) } answers {
            record(existsInTransaction)
            true
        }
        every { storage.deleteAfterCommit(any()) } answers { record(deleteInTransaction) }
        clearRecords()
    }

    @Test
    fun `포트폴리오 등록은 업로드 확인을 트랜잭션 밖에서 한다`() {
        portfolioService.create(portfolio("등록"))

        assertThat(existsInTransaction).containsOnly(false)
        assertThat(portfolioTitles()).containsExactly("등록")
    }

    @Test
    fun `포트폴리오 수정은 업로드 확인을 트랜잭션 밖에서 하고 이전 이미지 삭제 요청은 트랜잭션 안에서 한다`() {
        val created = portfolioService.create(portfolio("수정 전"))
        clearRecords()

        portfolioService.update(created.id, portfolio("수정 후"))

        assertThat(existsInTransaction).containsOnly(false)
        assertThat(deleteInTransaction).containsExactly(true)
        verify { storage.deleteAfterCommit(match { it.toSet() == setOf(created.imageKey, created.thumbnailKey) }) }
        assertThat(portfolioTitles()).containsExactly("수정 후")
    }

    @Test
    fun `포트폴리오 삭제는 이미지 삭제 요청을 트랜잭션 안에서 한다`() {
        val created = portfolioService.create(portfolio("삭제"))

        portfolioService.delete(created.id)

        assertThat(deleteInTransaction).containsExactly(true)
        assertThat(portfolioTitles()).isEmpty()
    }

    @Test
    fun `공지 등록은 업로드 확인을 트랜잭션 밖에서 한다`() {
        val key = noticeKey()

        noticeService.create(notice("등록", key))

        assertThat(existsInTransaction).containsOnly(false)
        assertThat(noticeTitles()).containsExactly("등록")
        assertThat(noticeImageKeys()).containsExactly(key)
    }

    @Test
    fun `공지 수정은 업로드 확인을 트랜잭션 밖에서 하고 이전 이미지 삭제 요청은 트랜잭션 안에서 한다`() {
        val removed = noticeKey()
        val added = noticeKey()
        val created = noticeService.create(notice("수정 전", removed))
        clearRecords()

        noticeService.update(created.id, notice("수정 후", added))

        assertThat(existsInTransaction).containsOnly(false)
        assertThat(deleteInTransaction).containsExactly(true)
        verify { storage.deleteAfterCommit(listOf(removed)) }
        assertThat(noticeTitles()).containsExactly("수정 후")
        assertThat(noticeImageKeys()).containsExactly(added)
    }

    @Test
    fun `공지 삭제는 이미지 삭제 요청을 트랜잭션 안에서 한다`() {
        val created = noticeService.create(notice("삭제", noticeKey()))

        noticeService.delete(created.id)

        assertThat(deleteInTransaction).containsExactly(true)
        assertThat(noticeTitles()).isEmpty()
        assertThat(noticeImageKeys()).isEmpty()
    }

    @Test
    fun `이미 쓰는 이미지 키로 포트폴리오를 등록하면 실패하고 새 행이 남지 않는다`() {
        val first = portfolioService.create(portfolio("먼저"))

        val ex = assertThrows<BusinessException> {
            portfolioService.create(portfolio("나중").copy(thumbnailKey = first.thumbnailKey))
        }

        assertThat(ex.result).isEqualTo(ContentResult.IMAGE_KEY_IN_USE)
        assertThat(portfolioTitles()).containsExactly("먼저")
    }

    @Test
    fun `이미 쓰는 이미지 키로 공지를 등록하면 실패하고 공지와 이미지 행이 남지 않는다`() {
        val taken = noticeKey()
        noticeService.create(notice("먼저", taken))

        val ex = assertThrows<BusinessException> { noticeService.create(notice("나중", noticeKey(), taken)) }

        assertThat(ex.result).isEqualTo(ContentResult.IMAGE_KEY_IN_USE)
        assertThat(noticeTitles()).containsExactly("먼저")
        assertThat(noticeImageKeys()).containsExactly(taken)
    }

    private fun record(calls: MutableList<Boolean>) {
        calls += TransactionSynchronizationManager.isActualTransactionActive()
    }

    private fun clearRecords() {
        existsInTransaction.clear()
        deleteInTransaction.clear()
    }

    private fun portfolioTitles() = transaction(database) { PortfolioTable.selectAll().map { it[PortfolioTable.title] } }

    private fun noticeTitles() = transaction(database) { NoticeTable.selectAll().map { it[NoticeTable.title] } }

    private fun noticeImageKeys() = transaction(database) { NoticeImageTable.selectAll().map { it[NoticeImageTable.imageKey] } }

    private fun noticeKey() = "notice/${UUID.randomUUID()}.webp"

    private fun notice(title: String, vararg imageKeys: String) =
        NoticeCommand(title = title, body = "본문", imageKeys = imageKeys.toList())

    private fun portfolio(title: String) = PortfolioCommand(
        title = title,
        category = "HOSPITAL",
        imageKey = "portfolio/${UUID.randomUUID()}.webp",
        thumbnailKey = "portfolio/${UUID.randomUUID()}_thumb.webp",
    )

    companion object {

        private const val DATABASE_NAME = "content-transaction-boundary"
    }
}
