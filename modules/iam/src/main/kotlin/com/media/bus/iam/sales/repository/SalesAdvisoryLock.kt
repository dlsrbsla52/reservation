package com.media.bus.iam.sales.repository

import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.util.*

/** 이름으로 정한 PostgreSQL advisory lock을 트랜잭션이 끝날 때까지 잡는다 */
internal fun lockUntilCommit(name: String) {
    val key = UUID.nameUUIDFromBytes(name.toByteArray()).mostSignificantBits
    TransactionManager.current().exec("SELECT pg_advisory_xact_lock(?)", listOf(LongColumnType() to key)) { }
}
