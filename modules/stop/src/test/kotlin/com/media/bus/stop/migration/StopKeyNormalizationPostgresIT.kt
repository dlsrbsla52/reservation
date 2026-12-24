package com.media.bus.stop.migration

import com.media.bus.stop.dto.external.PublicApiStop
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.StopUpdateHistoryEntity
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.*

/** 정류장 표준 ID 정리 changelog(V005 중복 정리, V006 키 칸, V007 ars_no 형식) 검증 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("정류장 표준 ID 정리 changelog PostgreSQL 검증")
class StopKeyNormalizationPostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"

    private lateinit var mainUrl: String

    @BeforeAll
    fun setUp() {
        mainUrl = freshDatabase("stop_key_it")
        migrate(mainUrl, BEFORE_V005)
        connect(mainUrl).use { it.insertMainFixture() }
        migrate(mainUrl, FULL)
    }

    @Test
    fun `짝 있는 옛 방향 줄만 지우고 새 방향 줄과 고아 줄은 남긴다`() {
        val ids = connect(mainUrl).use { it.uuids("SELECT id FROM stop.stop") }

        assertThat(ids).containsExactlyInAnyOrder(NEW_A, NEW_B, NEW_C, ORPHAN_OLD, ORPHAN_NEW, MANUAL, MANUAL_SAME)
    }

    @Test
    fun `짝 없는 옛 방향 줄은 같은 UUID로 두 칸을 맞바꿔 남긴다`() {
        val row = connect(mainUrl).use { it.strings("SELECT stop_id || '/' || ars_no FROM stop.stop WHERE id = '$ORPHAN_OLD'") }

        assertThat(row).containsExactly("100000007/10007")
    }

    @Test
    fun `정리 뒤 모든 stop_id 는 9자리이고 칸이 뒤집힌 쌍이 없다`() {
        connect(mainUrl).use {
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop WHERE stop_id !~ '^[0-9]{9}$'")).isZero()
            assertThat(
                it.count("SELECT COUNT(*) FROM stop.stop a JOIN stop.stop b ON a.stop_id = b.ars_no AND a.ars_no = b.stop_id AND a.id <> b.id"),
            ).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop WHERE ars_no !~ '^[0-9]{5}$'")).isZero()
        }
    }

    @Test
    fun `stop_id 와 node_id 가 같은 줄은 자기 자신과 짝이 되지 않아 정리를 막지 않고 정류장 번호만 비운다`() {
        connect(mainUrl).use {
            assertThat(it.strings("SELECT stop_id FROM stop.stop WHERE id = '$MANUAL_SAME'")).containsExactly("100000010")
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop WHERE id = '$MANUAL_SAME' AND ars_no IS NULL")).isEqualTo(1)
        }
    }

    @Test
    fun `병합 기록에 지운 줄과 남긴 줄의 짝과 표준 ID를 남긴다`() {
        val rows = connect(mainUrl).use {
            it.strings("SELECT old_id || '>' || new_id || '>' || standard_stop_id FROM stop.stop_merge_map")
        }

        assertThat(rows).containsExactlyInAnyOrder(
            "$OLD_A>$NEW_A>100000001",
            "$OLD_B>$NEW_B>100000002",
            "$OLD_C>$NEW_C>100000003",
        )
    }

    @Test
    fun `지울 줄에만 있던 단가와 단가 이력은 남길 줄로 옮기고 남길 줄의 단가는 그대로 둔다`() {
        connect(mainUrl).use {
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_price WHERE id = '$PRICE_A'")).containsExactly(NEW_A)
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_price WHERE id = '$PRICE_B'")).containsExactly(NEW_B)
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_price_history")).containsOnly(NEW_A).hasSize(2)
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop_price")).isEqualTo(2)
        }
    }

    @Test
    fun `변경 이력의 정류장 번호·표준 ID·UUID 문자열은 남길 줄 UUID가 되고 칸 타입은 UUID다`() {
        connect(mainUrl).use {
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_update_history WHERE id = '$HISTORY_BY_ARS'")).containsExactly(NEW_C)
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_update_history WHERE id = '$HISTORY_BY_STANDARD_ID'")).containsExactly(NEW_C)
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_update_history WHERE id = '$HISTORY_OF_ORPHAN'")).containsExactly(ORPHAN_OLD)
            assertThat(it.uuids("SELECT stop_id FROM stop.stop_update_history WHERE id = '$HISTORY_BY_UUID'")).containsExactly(NEW_A)
            assertThat(it.strings(columnTypeSql("stop_update_history", "stop_id"))).containsExactly("uuid")
        }
    }

    @Test
    fun `옛 방향 줄에서 기록된 변경 이력의 표준 ID 는 그 시점 정류장 번호로 바꾸고 정류장 번호가 아닌 값은 비운다`() {
        connect(mainUrl).use {
            assertThat(
                it.strings("SELECT old_ars_no || '/' || new_ars_no FROM stop.stop_update_history WHERE id = '$HISTORY_BY_ARS'"),
            ).containsExactly("10003/10003")
            assertThat(
                it.strings("SELECT old_ars_no || '/' || new_ars_no FROM stop.stop_update_history WHERE id = '$HISTORY_OF_ORPHAN'"),
            ).containsExactly("10007/10007")
            assertThat(
                it.strings("SELECT old_ars_no || '/' || new_ars_no FROM stop.stop_update_history WHERE id = '$HISTORY_BY_STANDARD_ID'"),
            ).containsExactly("10003/10003")
            assertThat(
                it.count(
                    "SELECT COUNT(*) FROM stop.stop_update_history WHERE id = '$HISTORY_BY_UUID' AND old_ars_no IS NULL AND new_ars_no IS NULL",
                ),
            )
                .isEqualTo(1)
        }
    }

    @Test
    fun `예전 JPA가 만든 변경 이력 FK는 없어진다`() {
        val fkCount = connect(mainUrl).use {
            it.count("SELECT COUNT(*) FROM pg_constraint WHERE conrelid = 'stop.stop_update_history'::regclass AND contype = 'f'")
        }

        assertThat(fkCount).isZero()
    }

    @Test
    fun `node_id 는 ars_no 로 바뀌고 출처는 등록 주체에 따라 채운다`() {
        connect(mainUrl).use {
            assertThat(it.strings(columnTypeSql("stop", "node_id"))).isEmpty()
            assertThat(
                it.strings(
                    "SELECT is_nullable FROM information_schema.columns WHERE table_schema = 'stop' AND table_name = 'stop' AND column_name = 'ars_no'",
                ),
            )
                .containsExactly("YES")
            assertThat(
                it.strings("SELECT DISTINCT source FROM stop.stop WHERE registered_by_source = 'USER'"),
            ).containsExactly(StopSource.MANUAL.name)
            assertThat(
                it.strings("SELECT DISTINCT source FROM stop.stop WHERE registered_by_source = 'SYSTEM'"),
            ).containsExactly(StopSource.SEOUL_API.name)
        }
    }

    @Test
    fun `5자리 stop_id INSERT 는 CHECK 제약으로 실패하고 ars_no 는 비워 둘 수 있다`() {
        connect(mainUrl).use {
            val ex = assertThrows<SQLException> { it.insertKeyedStop(UUID.randomUUID(), "12345", "12345") }
            assertThat(ex.sqlState).isEqualTo("23514")
            assertThat(ex.message).contains("ck_stop_stop_id_format")

            it.insertKeyedStop(UUID.randomUUID(), "100000099", null)
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop WHERE stop_id = '100000099' AND ars_no IS NULL")).isEqualTo(1)
            it.update("DELETE FROM stop.stop WHERE stop_id = '100000099'")
        }
    }

    @Test
    fun `5자리가 아닌 ars_no INSERT 는 V007 CHECK 로 실패하고 5자리는 들어간다`() {
        connect(mainUrl).use {
            listOf("1234", "123456", "1234a", "", "100000098").forEach { arsNo ->
                val ex = assertThrows<SQLException> { it.insertKeyedStop(UUID.randomUUID(), "100000098", arsNo) }
                assertThat(ex.sqlState).isEqualTo("23514")
                assertThat(ex.message).contains("ck_stop_ars_no_format")
            }

            it.insertKeyedStop(UUID.randomUUID(), "100000098", "10098")
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop WHERE stop_id = '100000098' AND ars_no = '10098'")).isEqualTo(1)
            it.update("DELETE FROM stop.stop WHERE stop_id = '100000098'")
        }
    }

    @Test
    fun `V007 사전 검사는 5자리가 아닌 ars_no 가 있으면 건수를 담아 멈추고 아무것도 바꾸지 않는다`() {
        val url = freshDatabase("stop_key_it_v007_halt")
        migrate(url, FULL)
        rollbackThrough(url, "V007-1")
        connect(url).use {
            assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isZero()
            it.insertKeyedStop(UUID.randomUUID(), "100000001", "1234")
            it.insertKeyedStop(UUID.randomUUID(), "100000002", "")
            it.insertKeyedStop(UUID.randomUUID(), "100000003", "10003")
        }
        val before = connect(url).use { it.strings(KEYED_STOP_SNAPSHOT_SQL) }

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains("V007 사전 검사 실패", "5자리 숫자가 아닌 값 2건")
        connect(url).use {
            assertThat(it.strings(KEYED_STOP_SNAPSHOT_SQL)).containsExactlyInAnyOrderElementsOf(before)
            assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id LIKE 'V007-%'")).isZero()
        }
    }

    @Test
    fun `V007 을 롤백하면 ars_no CHECK 만 없어지고 다시 적용할 수 있다`() {
        val url = freshDatabase("stop_key_it_v007_rollback")
        migrate(url, FULL)

        rollbackThrough(url, "V007-1")

        connect(url).use {
            assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_stop_stop_id_format'")).isEqualTo(1)
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id LIKE 'V007-%'")).isZero()
        }

        migrate(url, FULL)

        connect(url).use { assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isEqualTo(1) }
    }

    @Test
    fun `stop_id 와 node_id 가 모두 9자리가 아닌 줄이 있으면 사전 검사 1 에서 멈추고 아무것도 바꾸지 않는다`() {
        assertHaltsAtV005("stop_key_it_halt1", "V005 사전 검사 (1) 실패") {
            insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
            insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
            insertLegacyStop(UUID.randomUUID(), "1234", "5678", "형식이 다른 정류장")
        }
    }

    @Test
    fun `같은 표준 ID 를 가리키는 옛 방향 줄이 둘이면 사전 검사 2 에서 멈추고 아무것도 바꾸지 않는다`() {
        assertHaltsAtV005("stop_key_it_halt2", "V005 사전 검사 (2) 실패") {
            insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
            insertLegacyStop(OLD_B, "10011", "100000001", "정류장 가 맞은편")
            insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
        }
    }

    @Test
    fun `지울 줄과 남길 줄 모두 단가가 있으면 사전 검사 3 에서 멈추고 아무것도 바꾸지 않는다`() {
        assertHaltsAtV005("stop_key_it_halt3", "V005 사전 검사 (3) 실패") {
            insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
            insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
            insertPrice(PRICE_A, OLD_A)
            insertPrice(PRICE_B, NEW_A)
        }
    }

    @Test
    fun `정류장을 찾을 수 없는 변경 이력이 있으면 사전 검사 4 에서 멈추고 아무것도 바꾸지 않는다`() {
        assertHaltsAtV005("stop_key_it_halt4", "V005 사전 검사 (4) 실패") {
            insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
            insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
            insertHistory(HISTORY_BY_ARS, "19999", oldNodeId = "19999")
        }
    }

    @Test
    fun `두 칸이 서로 뒤바뀐 9자리 줄 쌍이 있으면 사후 검사에서 멈추고 V005 정리 전체를 되돌린다`() {
        assertHaltsAtV005("stop_key_it_post", "칸이 뒤집힌 정류장 쌍이 남았습니다") {
            insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
            insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
            insertPrice(PRICE_A, OLD_A)
            insertLegacyStop(UUID.randomUUID(), "100000011", "100000012", "정류장 라", registeredBySource = "USER")
            insertLegacyStop(UUID.randomUUID(), "100000012", "100000011", "정류장 마", registeredBySource = "USER")
        }
    }

    @Test
    fun `V006 을 롤백하면 node_id 와 변경 이력 칸과 칸 설명이 예전대로 돌아가고 다시 적용할 수 있다`() {
        val url = freshDatabase("stop_key_it_rollback")
        migrate(url, FULL)

        rollbackThrough(url, "V006-1")

        connect(url).use {
            assertThat(it.strings(columnTypeSql("stop", "node_id"))).containsExactly("character varying")
            assertThat(it.strings(nullableSql("stop", "node_id"))).containsExactly("NO")
            assertThat(it.strings(columnTypeSql("stop", "source"))).isEmpty()
            assertThat(it.strings(columnTypeSql("stop_update_history", "stop_id"))).containsExactly("character varying")
            assertThat(it.strings(columnTypeSql("stop_update_history", "old_node_id"))).containsExactly("character varying")
            assertThat(it.strings(columnCommentSql("stop", "node_id"))).containsExactly("노드 ID (NODE_ID, 공공 API 제공)")
            assertThat(it.count("SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_stop_stop_id_format'")).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id LIKE 'V006-%'")).isZero()
            assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isZero()
        }

        migrate(url, FULL)

        connect(url).use {
            assertThat(it.strings(columnTypeSql("stop", "ars_no"))).containsExactly("character varying")
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id LIKE 'V006-%'")).isEqualTo(V006_CHANGESET_COUNT.toLong())
        }
    }

    @Test
    fun `빈 DB에서는 아무것도 지우지 않고 키 제약만 건다`() {
        val url = freshDatabase("stop_key_it_empty")

        migrate(url, FULL)

        connect(url).use {
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop_merge_map")).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_stop_stop_id_format'")).isEqualTo(1)
            assertThat(it.count(ARS_NO_CHECK_COUNT_SQL)).isEqualTo(1)
        }
    }

    @Test
    fun `정리 뒤 코드의 테이블 정의로 공공 API 변경을 감지하면 변경 이력이 저장된다`() {
        val url = freshDatabase("stop_key_it_code")
        migrate(url, FULL)
        val db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)

        val before = PublicApiStop("100000001", "정류장 가", BigDecimal("127.0"), BigDecimal("37.5"), "10001", StopType.CENTER_LANE)
        val stopId = transaction(db) { StopEntity.createFromPublicApi(before).id.value }
        val history = transaction(db) {
            StopEntity.find { StopTable.stopId eq "100000001" }.single()
                .applyUpdate(before.copy(stopName = "정류장 나", arsNo = "10002"), ChangeSource.SYSTEM)
        }

        assertThat(history).isNotNull()
        transaction(db) {
            val saved = StopUpdateHistoryEntity.all().single()
            assertThat(saved.stopId.value).isEqualTo(stopId)
            assertThat(saved.oldArsNo).isEqualTo("10001")
            assertThat(saved.newArsNo).isEqualTo("10002")
            val stop = StopEntity[stopId]
            assertThat(stop.arsNo).isEqualTo("10002")
            assertThat(stop.stopSource).isEqualTo(StopSource.SEOUL_API)
        }
    }

    /** 짝(옛 방향 단가 보유·새 방향 단가 보유·변경 이력 보유), 고아(옛·새 방향), 수기 등록 줄(두 칸이 같은 줄 포함)과 공유 DB에 있는 예전 JPA FK를 넣는다. */
    private fun Connection.insertMainFixture() {
        insertLegacyStop(OLD_A, "10001", "100000001", "정류장 가")
        insertLegacyStop(NEW_A, "100000001", "10001", "정류장 가")
        insertLegacyStop(OLD_B, "10002", "100000002", "정류장 나")
        insertLegacyStop(NEW_B, "100000002", "10002", "정류장 나 새이름")
        insertLegacyStop(OLD_C, "10003", "100000003", "정류장 다")
        insertLegacyStop(NEW_C, "100000003", "10003", "정류장 다")
        insertLegacyStop(ORPHAN_OLD, "10007", "100000007", "3월에만 있는 정류장")
        insertLegacyStop(ORPHAN_NEW, "100000008", "10008", "7월에만 있는 정류장")
        insertLegacyStop(MANUAL, "100000009", "10009", "수기 정류장", registeredBySource = "USER")
        insertLegacyStop(MANUAL_SAME, "100000010", "100000010", "두 칸이 같은 수기 정류장", registeredBySource = "USER")

        insertPrice(PRICE_A, OLD_A)
        insertPrice(PRICE_B, NEW_B)
        update(
            "INSERT INTO stop.stop_price_history (id, stop_id, new_price, change_type) VALUES ('${UUID.randomUUID()}', '$OLD_A', 12345, 'CREATE')",
        )
        update(
            "INSERT INTO stop.stop_price_history (id, stop_id, previous_price, new_price, change_type) VALUES ('${UUID.randomUUID()}', '$OLD_A', 12345, 23456, 'UPDATE')",
        )

        insertHistory(HISTORY_BY_ARS, "10003", oldNodeId = "100000003")
        insertHistory(HISTORY_BY_STANDARD_ID, "100000003", oldNodeId = "10003")
        insertHistory(HISTORY_OF_ORPHAN, "10007", oldNodeId = "100000007")
        insertHistory(HISTORY_BY_UUID, OLD_A.toString(), oldNodeId = "100000001")
        update(
            "ALTER TABLE stop.stop_update_history ADD CONSTRAINT fkadarx4qdxxcwbagyiobi4xl64 FOREIGN KEY (stop_id) REFERENCES stop.stop (stop_id) NOT VALID",
        )
    }

    private fun Connection.insertLegacyStop(
        id: UUID,
        stopId: String,
        nodeId: String,
        name: String,
        registeredBySource: String = "SYSTEM",
    ) =
        update(
            "INSERT INTO stop.stop (id, stop_id, stop_name, x_crd, y_crd, node_id, stops_type, registered_by_source) " +
                "VALUES ('$id', '$stopId', '$name', 127.0, 37.5, '$nodeId', 'CENTER_LANE', '$registeredBySource')",
        )

    private fun Connection.insertKeyedStop(
        id: UUID,
        stopId: String,
        arsNo: String?,
    ) =
        update(
            "INSERT INTO stop.stop (id, stop_id, stop_name, x_crd, y_crd, ars_no, stops_type, registered_by_source, source) " +
                "VALUES ('$id', '$stopId', '검사용 정류장', 127.0, 37.5, ${arsNo?.let { "'$it'" } ?: "NULL"}, 'CENTER_LANE', 'USER', 'MANUAL')",
        )

    private fun Connection.insertPrice(id: UUID, stopId: UUID) =
        update("INSERT INTO stop.stop_price (id, stop_id, unit_price) VALUES ('$id', '$stopId', 23456)")

    private fun Connection.insertHistory(
        id: UUID,
        stopId: String,
        oldNodeId: String,
    ) =
        update(
            "INSERT INTO stop.stop_update_history (id, stop_id, old_node_id, new_node_id, change_source) " +
                "VALUES ('$id', '$stopId', '$oldNodeId', '$oldNodeId', 'SYSTEM')",
        )

    private fun freshDatabase(name: String): String {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS $name WITH (FORCE)")
            it.update("CREATE DATABASE $name")
        }

        return adminUrl.substringBeforeLast('/') + "/" + name
    }

    /** V005 이전 상태에 픽스처를 넣고 나머지를 적용하면 [expected] 메시지로 멈추고 정류장·병합 기록·적용 이력이 그대로인지 확인한다. */
    private fun assertHaltsAtV005(
        name: String,
        expected: String,
        fixture: Connection.() -> Unit,
    ) {
        val url = freshDatabase(name)
        migrate(url, BEFORE_V005)
        connect(url).use { it.fixture() }
        val before = connect(url).use { it.strings(STOP_SNAPSHOT_SQL) }

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains(expected)
        connect(url).use {
            assertThat(it.strings(STOP_SNAPSHOT_SQL)).containsExactlyInAnyOrderElementsOf(before)
            assertThat(it.count("SELECT COUNT(*) FROM stop.stop_merge_map")).isZero()
            assertThat(it.strings("SELECT id FROM databasechangelog WHERE id LIKE 'V005-%' OR id LIKE 'V006-%'")).containsExactly("V005-1")
        }
    }

    private fun migrate(url: String, changelog: String) {
        connect(url).use { liquibase(it, changelog).update("") }
    }

    /** [changeSetId]부터 마지막으로 적용한 changeSet까지 적용 역순으로 되돌린다. 뒤에 changelog가 늘어도 개수를 고치지 않는다. */
    private fun rollbackThrough(url: String, changeSetId: String) {
        connect(url).use { connection ->
            val count = connection.count(
                "SELECT COUNT(*) FROM databasechangelog " +
                    "WHERE orderexecuted >= (SELECT orderexecuted FROM databasechangelog WHERE id = '$changeSetId')",
            )
            liquibase(connection, FULL).rollback(count.toInt(), "")
        }
    }

    private fun liquibase(connection: Connection, changelog: String): Liquibase {
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))

        return Liquibase(changelog, ClassLoaderResourceAccessor(), database)
    }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.count(sql: String): Long =
        createStatement().use { st -> st.executeQuery(sql).use { rs -> rs.next(); rs.getLong(1) } }

    private fun Connection.strings(sql: String): List<String> =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
        }

    private fun Connection.uuids(sql: String): List<UUID> = strings(sql).map(UUID::fromString)

    private fun columnTypeSql(table: String, column: String) =
        "SELECT data_type FROM information_schema.columns WHERE table_schema = 'stop' AND table_name = '$table' AND column_name = '$column'"

    private fun nullableSql(table: String, column: String) =
        "SELECT is_nullable FROM information_schema.columns WHERE table_schema = 'stop' AND table_name = '$table' AND column_name = '$column'"

    private fun columnCommentSql(table: String, column: String) =
        "SELECT col_description('stop.$table'::regclass, attnum) FROM pg_attribute WHERE attrelid = 'stop.$table'::regclass AND attname = '$column'"

    private fun messageChain(ex: Throwable): String =
        generateSequence(ex) { it.cause }.mapNotNull { it.message }.joinToString(" | ")

    companion object {

        private const val BEFORE_V005 = "db/changelog-it/stop-before-v005.xml"
        private const val FULL = "db/changelog/stop/db.changelog-master.xml"
        private const val V006_CHANGESET_COUNT = 4
        private const val STOP_SNAPSHOT_SQL = "SELECT id || '/' || stop_id || '/' || node_id FROM stop.stop"
        private const val KEYED_STOP_SNAPSHOT_SQL = "SELECT id || '/' || stop_id || '/' || COALESCE(ars_no, '(null)') FROM stop.stop"
        private const val ARS_NO_CHECK_COUNT_SQL = "SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_stop_ars_no_format'"

        private val OLD_A: UUID = UUID.fromString("00000000-0000-7000-8000-000000000001")
        private val NEW_A: UUID = UUID.fromString("00000000-0000-7000-8000-000000000002")
        private val OLD_B: UUID = UUID.fromString("00000000-0000-7000-8000-000000000003")
        private val NEW_B: UUID = UUID.fromString("00000000-0000-7000-8000-000000000004")
        private val OLD_C: UUID = UUID.fromString("00000000-0000-7000-8000-000000000005")
        private val NEW_C: UUID = UUID.fromString("00000000-0000-7000-8000-000000000006")
        private val ORPHAN_OLD: UUID = UUID.fromString("00000000-0000-7000-8000-000000000007")
        private val ORPHAN_NEW: UUID = UUID.fromString("00000000-0000-7000-8000-000000000008")
        private val MANUAL: UUID = UUID.fromString("00000000-0000-7000-8000-000000000009")
        private val MANUAL_SAME: UUID = UUID.fromString("00000000-0000-7000-8000-000000000010")

        private val PRICE_A: UUID = UUID.fromString("00000000-0000-7000-8000-000000000011")
        private val PRICE_B: UUID = UUID.fromString("00000000-0000-7000-8000-000000000012")

        private val HISTORY_BY_ARS: UUID = UUID.fromString("00000000-0000-7000-8000-000000000021")
        private val HISTORY_BY_STANDARD_ID: UUID = UUID.fromString("00000000-0000-7000-8000-000000000022")
        private val HISTORY_OF_ORPHAN: UUID = UUID.fromString("00000000-0000-7000-8000-000000000023")
        private val HISTORY_BY_UUID: UUID = UUID.fromString("00000000-0000-7000-8000-000000000024")
    }
}
