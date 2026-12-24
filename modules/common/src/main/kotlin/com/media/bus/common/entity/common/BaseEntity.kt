package com.media.bus.common.entity.common

import com.media.bus.common.time.seoulNow
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.EntityBatchUpdate
import org.jetbrains.exposed.v1.dao.java.UUIDEntity
import java.util.*

/**
 * ## UUID PK 기반 DAO 엔티티 공통 추상 클래스
 */
abstract class BaseEntity(
    id: EntityID<UUID>,
) : UUIDEntity(id)

/**
 * ## 감사 컬럼 포함 DAO 엔티티 공통 추상 클래스
 *
 * - `table` 파라미터: 이 엔티티가 매핑되는 `DateBaseTable` 구현체
 * - `updatedAt`은 바뀐 칸이 DB로 나갈 때([flush]) 자동으로 채운다. 직접 넣으면 그 값을 저장한다.
 * - 나가기 전에 읽은 `updatedAt`은 고치기 전 값이다. 응답에 담으려면 먼저 flush하거나 직접 넣는다.
 */
abstract class DateBaseEntity(
    id: EntityID<UUID>,
    private val table: DateBaseTable,
) : BaseEntity(id) {

    val createdAt by table.createdAt
    var updatedAt by table.updatedAt

    /**
     * 바뀐 칸이 있고 호출자가 `updatedAt`을 넣지 않았으면 지금 시각을 함께 저장한다.
     *
     * 단건 flush와 커밋 직전의 묶음 flush(`EntityCache.updateEntities`)가 모두 이 함수를 부른다.
     * 새 엔티티는 `new()`가 기본값을 `writeValues`에 넣어 두므로 여기서 바꾸지 않는다.
     * 프로퍼티에 대입하면 처리 중인 엔티티가 수정 예약에 다시 들어가므로 `writeValues`에 바로 넣는다.
     */
    override fun flush(batch: EntityBatchUpdate?): Boolean {
        val updatedAtColumn = table.updatedAt as Column<Any?>

        if (writeValues.isNotEmpty() && updatedAtColumn !in writeValues) writeValues[updatedAtColumn] = seoulNow()

        return super.flush(batch)
    }
}
