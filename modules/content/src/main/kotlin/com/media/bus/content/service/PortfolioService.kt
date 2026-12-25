package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.validation.InputValidator
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.dto.PortfolioView
import com.media.bus.content.dto.Registered
import com.media.bus.content.entity.PortfolioEntity
import com.media.bus.content.entity.enums.ImagePurpose
import com.media.bus.content.entity.enums.PortfolioCategory
import com.media.bus.content.repository.PortfolioRepository
import com.media.bus.content.result.ContentResult
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.isDuplicate
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 포트폴리오 조회·관리 */
@Service
class PortfolioService(
    private val portfolioRepository: PortfolioRepository,
    private val contentImageService: ContentImageService,
    private val portfolioWriter: PortfolioWriter,
    private val storage: ContentStorage,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 공개 목록. 노출 중인 항목만 정렬 순서대로 돌려준다. */
    @Transactional(readOnly = true)
    fun getPublicPage(
        category: String?,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<PortfolioView> =
        page(category, keyword, visibleOnly = true, page, size)

    /** 공개 상세. 숨긴 항목은 없는 것으로 본다. */
    @Transactional(readOnly = true)
    fun getPublic(id: UUID): PortfolioView {
        val entity = portfolioRepository.findById(id)?.takeIf { it.visible }
            ?: throw BusinessException(ContentResult.PORTFOLIO_NOT_FOUND)

        return toView(entity)
    }

    /** 관리자 목록. 숨긴 항목도 포함한다. */
    @Transactional(readOnly = true)
    fun getAdminPage(
        category: String?,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<PortfolioView> =
        page(category, keyword, visibleOnly = false, page, size)

    @Transactional(readOnly = true)
    fun get(id: UUID): PortfolioView = toView(find(id))

    /** 목록 맨 앞에 등록한다. 같은 이관 식별자가 있으면 새로 만들지 않고 기존 항목을 `created = false`로 돌려준다. */
    fun register(command: PortfolioCommand): Registered<PortfolioView> {
        InputValidator.validate(command)
        command.legacyIdx?.let { idx -> portfolioWriter.findByLegacyIdx(idx)?.let { return Registered(it, created = false) } }
        val category = parseCategory(command.category)
        contentImageService.verifyUploaded(ImagePurpose.PORTFOLIO, setOf(command.imageKey, command.thumbnailKey))

        return try {
            val portfolio = portfolioWriter.insert(command, category)
            log.info("[PortfolioService] 포트폴리오 등록: id={}", portfolio.id)
            Registered(portfolio, created = true)
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e

            val existing = command.legacyIdx?.let { portfolioWriter.findByLegacyIdx(it) } ?: throw e
            log.info("[PortfolioService] 먼저 등록된 포트폴리오를 돌려줌: id={}", existing.id)
            Registered(existing, created = false)
        }
    }

    /** 내용을 수정한다. 교체된 이미지는 커밋 후 저장소에서 지운다. */
    fun update(id: UUID, command: PortfolioCommand): PortfolioView {
        InputValidator.validate(command)
        val current = portfolioWriter.currentKeys(id)
        val category = parseCategory(command.category)
        val added = setOf(command.imageKey, command.thumbnailKey) - current
        contentImageService.verifyUploaded(ImagePurpose.PORTFOLIO, added)

        return portfolioWriter.update(id, command, category, verified = added)
            .also { log.info("[PortfolioService] 포트폴리오 수정: id={}", id) }
    }

    fun delete(id: UUID) {
        portfolioWriter.delete(id)
        log.info("[PortfolioService] 포트폴리오 삭제: id={}", id)
    }

    /** 화면에 보일 순서(앞쪽이 먼저)대로 받은 전체 ID로 정렬 순서를 다시 매긴다. */
    fun reorder(ids: List<UUID>) {
        portfolioWriter.reorder(ids)
        log.info("[PortfolioService] 포트폴리오 정렬 변경: count={}", ids.size)
    }

    private fun page(
        category: String?,
        keyword: String?,
        visibleOnly: Boolean,
        page: Int,
        size: Int,
    ): PageResult<PortfolioView> {
        ContentPaging.requireValidPage(page, size)
        val kw = ContentPaging.normalizeKeyword(keyword)
        val parsed = category?.takeIf { it.isNotBlank() }?.let(::parseCategory)

        return PageResult(
            items = portfolioRepository.findPage(parsed, kw, visibleOnly, page, size).map(::toView),
            totalCnt = portfolioRepository.count(parsed, kw, visibleOnly),
            pageRows = size,
            pageNum = page,
        )
    }

    private fun find(id: UUID): PortfolioEntity =
        portfolioRepository.findById(id) ?: throw BusinessException(ContentResult.PORTFOLIO_NOT_FOUND)

    private fun parseCategory(value: String): PortfolioCategory =
        PortfolioCategory.fromName(value) ?: throw BusinessException(ContentResult.INVALID_CATEGORY)

    private fun toView(entity: PortfolioEntity) = entity.toView(storage)
}
