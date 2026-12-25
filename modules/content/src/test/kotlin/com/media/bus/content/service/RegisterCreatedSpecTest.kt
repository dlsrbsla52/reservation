package com.media.bus.content.service

import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.NoticeView
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.dto.PortfolioView
import com.media.bus.content.dto.Registered
import com.media.bus.content.entity.NoticeTable
import com.media.bus.content.entity.PortfolioTable
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.contentTestContext
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.util.*

/** 등록이 새로 만든 것인지 기존 항목을 돌려준 것인지 알려 주는 값을 H2에서 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("콘텐츠 등록 결과의 신규 여부")
class RegisterCreatedSpecTest {

    private lateinit var database: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var portfolios: PortfolioService
    private lateinit var notices: NoticeService
    private val storage = mockk<ContentStorage>()

    @BeforeAll
    fun setUp() {
        database = ContentTestDatabase.connect(DATABASE_NAME)
        context = contentTestContext(DriverManagerDataSource("jdbc:h2:mem:$DATABASE_NAME;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "", ""), storage)
        portfolios = context.getBean(PortfolioService::class.java)
        notices = context.getBean(NoticeService::class.java)
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
        clearMocks(storage)
        every { storage.exists(any()) } returns true
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
    }

    @Test
    fun `포트폴리오를 새로 만들면 true이고 같은 이관 번호로 다시 등록하면 기존 항목과 false다`() {
        val first = portfolios.register(portfolio("먼저", legacyIdx = 1))
        val again = portfolios.register(portfolio("나중", legacyIdx = 1))
        val other = portfolios.register(portfolio("다른 번호", legacyIdx = 2))

        assertThat(listOf(first.created, again.created, other.created)).containsExactly(true, false, true)
        assertThat(again.item.id).isEqualTo(first.item.id)
        assertThat(again.item.title).isEqualTo("먼저")
        assertThat(count(PortfolioTable)).isEqualTo(2)
    }

    @Test
    fun `공지를 새로 만들면 true이고 같은 이관 번호로 다시 등록하면 기존 글과 false다`() {
        val first = notices.register(notice("먼저", legacyIdx = 1))
        val again = notices.register(notice("나중", legacyIdx = 1))
        val other = notices.register(notice("다른 번호", legacyIdx = 2))

        assertThat(listOf(first.created, again.created, other.created)).containsExactly(true, false, true)
        assertThat(again.item.id).isEqualTo(first.item.id)
        assertThat(again.item.title).isEqualTo("먼저")
        assertThat(count(NoticeTable)).isEqualTo(2)
    }

    @Test
    fun `이관 번호가 없으면 같은 제목으로 거듭 등록해도 늘 새로 만들고 true다`() {
        val savedPortfolios = List(2) { portfolios.register(portfolio("같은 제목")) }
        val savedNotices = List(2) { notices.register(notice("같은 제목")) }

        assertThat(savedPortfolios.map { it.created } + savedNotices.map { it.created }).hasSize(4).containsOnly(true)
        assertThat(count(PortfolioTable)).isEqualTo(2)
        assertThat(count(NoticeTable)).isEqualTo(2)
    }

    @Test
    fun `사전 조회 뒤 같은 이관 번호의 포트폴리오가 먼저 저장되면 이미지 키가 다르든 같든 먼저 저장된 항목과 false다`() {
        listOf(false, true).forEachIndexed { index, sameKeys ->
            val later = portfolio("나중", legacyIdx = index)
            val earlier = if (sameKeys) later.copy(title = "먼저") else portfolio("먼저", legacyIdx = index)
            val winners = mutableListOf<Registered<PortfolioView>>()
            whileChecking(later.imageKey) { winners += portfolios.register(earlier) }

            val result = portfolios.register(later)

            assertThat(winners.single().created).describedAs("같은 키: $sameKeys").isTrue()
            assertThat(result).describedAs("같은 키: $sameKeys").isEqualTo(Registered(portfolios.get(winners.single().item.id), created = false))
            assertThat(count(PortfolioTable)).isEqualTo(index + 1L)
        }
    }

    @Test
    fun `사전 조회 뒤 같은 이관 번호의 공지가 먼저 저장되면 이미지 키가 다르든 같든 먼저 저장된 글과 false다`() {
        listOf(false, true).forEachIndexed { index, sameKeys ->
            val key = noticeKey()
            val earlierKey = if (sameKeys) key else noticeKey()
            val winners = mutableListOf<Registered<NoticeView>>()
            whileChecking(key) { winners += notices.register(notice("먼저", listOf(earlierKey), legacyIdx = index)) }

            val result = notices.register(notice("나중", listOf(key), legacyIdx = index))

            assertThat(winners.single().created).describedAs("같은 키: $sameKeys").isTrue()
            assertThat(result).describedAs("같은 키: $sameKeys").isEqualTo(Registered(notices.get(winners.single().item.id), created = false))
            assertThat(count(NoticeTable)).isEqualTo(index + 1L)
        }
    }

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

    private fun count(table: Table): Long = transaction(database) { table.selectAll().count() }

    private fun noticeKey() = "notice/${UUID.randomUUID()}.webp"

    private fun portfolio(title: String, legacyIdx: Int? = null) = PortfolioCommand(
        title = title,
        category = "ETC",
        imageKey = "portfolio/${UUID.randomUUID()}.webp",
        thumbnailKey = "portfolio/${UUID.randomUUID()}_thumb.webp",
        legacyIdx = legacyIdx,
    )

    private fun notice(
        title: String,
        keys: List<String> = emptyList(),
        legacyIdx: Int? = null,
    ) = NoticeCommand(title = title, body = "본문", imageKeys = keys, legacyIdx = legacyIdx)

    private companion object {

        const val DATABASE_NAME = "register-created-spec"
    }
}
