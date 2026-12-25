package com.media.bus.content.storage

import com.media.bus.content.repository.ContentImageRepository
import io.mockk.every
import io.mockk.mockk

/** 지우려는 키를 쓰는 글이 없는 저장소 */
fun contentStorage(properties: ContentStorageProperties): ContentStorage =
    ContentStorage(properties, mockk<ContentImageRepository> { every { findInUse(any()) } returns emptySet() })
