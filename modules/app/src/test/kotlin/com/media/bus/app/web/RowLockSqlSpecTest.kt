package com.media.bus.app.web

import com.media.bus.app.support.SqlRecordingDataSource
import com.media.bus.app.support.SqlRecordingPostProcessor
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.content.dto.FaqCommand
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.entity.FaqEntity
import com.media.bus.content.entity.FaqTable
import com.media.bus.content.entity.NoticeEntity
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioEntity
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.entity.enums.FaqCategory
import com.media.bus.content.entity.enums.PortfolioCategory
import com.media.bus.content.service.FaqService
import com.media.bus.content.service.NoticeService
import com.media.bus.content.service.PortfolioService
import com.media.bus.content.storage.ContentStorage
import com.media.bus.stop.entity.StopPriceEntity
import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.service.StopPriceService
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.*
import javax.sql.DataSource

/** 겹친 변경을 한 건씩 처리하려고 행을 잠그는 SQL이 수정·삭제·순서 변경에서 실제로 나가는지 확인한다 */
@BusAppContextTest
@Import(SqlRecordingPostProcessor::class, RowLockSqlSpecTest.StorageMockConfig::class)
@DisplayName("수정·삭제·순서 변경의 행 잠금 SQL")
class RowLockSqlSpecTest {

    /** 외부 이미지 저장소만 목으로 바꾸는 설정 */
    @TestConfiguration
    class StorageMockConfig {

        @Bean
        @Primary
        fun mockContentStorage(): ContentStorage = mockk<ContentStorage>().also {
            every { it.publicUrl(any()) } answers { firstArg() }
            justRun { it.deleteAfterCommit(any()) }
        }
    }

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var noticeService: NoticeService

    @Autowired
    private lateinit var portfolioService: PortfolioService

    @Autowired
    private lateinit var faqService: FaqService

    @Autowired
    private lateinit var stopPriceService: StopPriceService

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            SchemaUtils.create(StopPriceHistoryTable, NoticeTable, NoticeImageTable, FaqTable, PortfolioTable)
            FaqTable.deleteAll()
            PortfolioTable.deleteAll()
        }
    }

    @Test
    fun `공지 수정과 삭제는 공지 행을 잠근다`() {
        val id = inTransaction { NoticeEntity.create(notice("처음")).id.value }

        val updating = record { noticeService.update(id, notice("고침")) }
        val deleting = record { noticeService.delete(id) }

        assertLocked("content.notice", updating)
        assertLocked("content.notice", deleting)
    }

    @Test
    fun `포트폴리오 수정과 삭제는 포트폴리오 행을 잠근다`() {
        val command = portfolio("처음")
        val id = inTransaction { PortfolioEntity.create(command, PortfolioCategory.ETC, 1).id.value }

        val updating = record { portfolioService.update(id, command.copy(title = "고침")) }
        val deleting = record { portfolioService.delete(id) }

        assertLocked("content.portfolio", updating)
        assertLocked("content.portfolio", deleting)
    }

    @Test
    fun `포트폴리오 순서 변경은 포트폴리오 행을 잠근다`() {
        val ids = inTransaction { (1..2).map { PortfolioEntity.create(portfolio("항목 $it"), PortfolioCategory.ETC, it).id.value } }

        assertLocked("content.portfolio", record { portfolioService.reorder(ids) })
    }

    @Test
    fun `FAQ 순서 변경은 FAQ 행을 잠근다`() {
        val command = FaqCommand(category = "MEDIA", question = "더미 질문", answer = "더미 답변")
        val ids = inTransaction { (1..2).map { FaqEntity.create(command, FaqCategory.MEDIA, it).id.value } }

        assertLocked("content.faq", record { faqService.reorder(ids.reversed()) })
    }

    @Test
    fun `정류장 단가 수정과 삭제는 단가 행을 잠근다`() {
        val stopId = UUID.randomUUID()
        inTransaction { StopPriceEntity.create(stopId, BigDecimal("1000"), null).id.value }

        val updating = record { stopPriceService.updatePrice(stopId, BigDecimal("2000"), null) }
        val deleting = record { stopPriceService.deletePrice(stopId, null) }

        assertLocked("stop.stop_price", updating)
        assertLocked("stop.stop_price", deleting)
    }

    private fun assertLocked(table: String, statements: List<String>) {
        val locking = Regex("""^select\b.*\bfrom ${Regex.escape(table)}\b.*\bfor update\b""", RegexOption.DOT_MATCHES_ALL)

        assertThat(statements.map { it.lowercase().replace("\"", "").trim() }).anyMatch { locking.containsMatchIn(it) }
    }

    private fun record(block: () -> Unit): List<String> = (dataSource as SqlRecordingDataSource).record(block)

    private fun notice(title: String) = NoticeCommand(title = title, body = "더미 본문")

    private fun portfolio(title: String) = PortfolioCommand(
        title = title,
        category = "ETC",
        imageKey = "portfolio/${UUID.randomUUID()}.webp",
        thumbnailKey = "portfolio/${UUID.randomUUID()}_thumb.webp",
    )

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }
}
