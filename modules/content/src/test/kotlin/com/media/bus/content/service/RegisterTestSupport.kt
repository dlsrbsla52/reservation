package com.media.bus.content.service

import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.NoticeView
import com.media.bus.content.dto.PortfolioCommand
import com.media.bus.content.dto.PortfolioView

/** 등록하고 항목만 돌려준다 */
fun PortfolioService.create(command: PortfolioCommand): PortfolioView = register(command).item

/** 등록하고 글만 돌려준다 */
fun NoticeService.create(command: NoticeCommand): NoticeView = register(command).item
