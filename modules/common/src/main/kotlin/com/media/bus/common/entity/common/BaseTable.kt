package com.media.bus.common.entity.common

import com.media.bus.common.time.seoulNow
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime

/**
 * ## UUID PK 기반 테이블 공통 추상 클래스
 *
 * 모든 테이블 object는 이 클래스를 상속한다.
 * `UUIDTable`이 `id` 컬럼(UUID PK)을 자동으로 제공한다.
 *
 * `UUIDTable`의 기본값은 무작위 UUID(버전 4)라, 여기서 [UuidV7]로 바꾼다.
 * 그래서 id를 주지 않은 DSL insert·batchInsert와 DAO `new`도 버전 7을 쓴다.
 */
abstract class BaseTable(
    name: String,
) : UUIDTable(name) {

    init {
        id.defaultValueFun = { EntityID(UuidV7.generate(), this) }
    }
}

/**
 * ## 감사 컬럼(createdAt, updatedAt) 포함 테이블
 *
 * `DateBaseTable`을 상속하면 `created_at`, `updated_at` 컬럼이 자동으로 포함된다.
 *
 * `updated_at`은 [DateBaseEntity]로 고친 행만 자동으로 바뀐다. DSL `update {}`에서는 직접 넣는다.
 */
abstract class DateBaseTable(
    name: String,
) : BaseTable(name) {

    val createdAt = createdAtColumn()
    val updatedAt = timestampWithTimeZone("updated_at")
        .also { it.defaultValueFun = { seoulNow() } }
}

/** `created_at` 칸을 만든다. 값을 주지 않으면 넣을 때의 서울 시각이 들어간다. */
fun Table.createdAtColumn(): Column<OffsetDateTime> =
    timestampWithTimeZone("created_at").also { it.defaultValueFun = { seoulNow() } }
