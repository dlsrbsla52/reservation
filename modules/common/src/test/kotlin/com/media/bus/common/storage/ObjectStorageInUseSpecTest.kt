package com.media.bus.common.storage

import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.test.FakeDeleteS3
import com.media.bus.common.test.LogCapture
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 객체를 지우기 직전에 쓰이는 키를 확인해 빼는 동작. 트랜잭션 밖의 삭제는 그 자리에서 끝나므로 기다리지 않고 확인한다 */
@DisplayName("ObjectStorage — 지우기 직전의 사용 확인")
class ObjectStorageInUseSpecTest {

    private val s3 = FakeDeleteS3()
    private val storage = ObjectStorage(
        properties = TestProperties(endpoint = s3.url),
        name = STORAGE_NAME,
        notConfigured = CommonResult.FAIL,
        failed = CommonResult.SERVICE_ERROR,
    )

    @AfterEach
    fun stopServer() {
        s3.close()
    }

    @Test
    fun `쓰이는 키는 빼고 나머지 키만 지운다`() {
        val asked = CopyOnWriteArrayList<List<String>>()

        storage.deleteAfterCommit(listOf("a.webp", "b.webp", "c.webp")) { keys ->
            asked.add(keys)
            setOf("b.webp")
        }

        assertThat(asked).hasSize(1)
        assertThat(asked.first()).containsExactlyInAnyOrder("a.webp", "b.webp", "c.webp")
        assertThat(s3.deleted).hasSize(1)
        assertThat(s3.deleted.first()).containsExactlyInAnyOrder("a.webp", "c.webp")
    }

    @Test
    fun `모든 키가 쓰이면 삭제 요청을 보내지 않는다`() {
        val asked = CopyOnWriteArrayList<List<String>>()

        storage.deleteAfterCommit(listOf("a.webp", "b.webp")) { keys ->
            asked.add(keys)
            keys.toSet()
        }

        assertThat(asked).hasSize(1)
        assertThat(s3.deleted).isEmpty()
    }

    @Test
    fun `키가 1000개를 넘으면 묶음마다 그 묶음을 지우기 직전에 확인한다`() {
        val keys = keys(1001)
        val asked = CopyOnWriteArrayList<List<String>>()
        val deletedBeforeCheck = CopyOnWriteArrayList<Int>()

        storage.deleteAfterCommit(keys) { batch ->
            asked.add(batch)
            deletedBeforeCheck.add(s3.deleted.size)
            setOf("k0001")
        }

        assertThat(asked.map { it.size }).containsExactly(1000, 1)
        assertThat(deletedBeforeCheck).containsExactly(0, 1)
        assertThat(s3.deleted.flatten()).containsExactlyInAnyOrderElementsOf(keys - "k0001")
    }

    @Test
    fun `사용 확인은 커밋 전에는 하지 않고 커밋한 뒤 다른 스레드에서 한다`() {
        val checked = CountDownLatch(1)
        val checkers = CopyOnWriteArrayList<Long>()

        transaction().executeWithoutResult {
            storage.deleteAfterCommit(listOf("a.webp", "b.webp")) {
                checkers.add(Thread.currentThread().threadId())
                checked.countDown()
                setOf("b.webp")
            }

            assertThat(checked.await(QUIET_MILLIS, TimeUnit.MILLISECONDS)).isFalse()
        }

        assertThat(checked.await(ARRIVAL_SECONDS, TimeUnit.SECONDS)).isTrue()
        assertThat(checkers).hasSize(1).doesNotContain(Thread.currentThread().threadId())
        assertThat(s3.nextDelete()).containsExactly("a.webp")
    }

    @Test
    fun `롤백되면 사용 확인도 삭제도 하지 않는다`() {
        val checked = CountDownLatch(1)

        transaction().executeWithoutResult { status ->
            storage.deleteAfterCommit(listOf("a.webp")) {
                checked.countDown()
                emptySet()
            }
            status.setRollbackOnly()
        }

        assertThat(checked.await(QUIET_MILLIS, TimeUnit.MILLISECONDS)).isFalse()
        assertThat(s3.deleted).isEmpty()
    }

    @Test
    fun `사용 확인이 실패하면 하나도 지우지 않고 예외 없이 저장소 이름과 키를 경고 로그로 남긴다`() {
        failures().forEach { failure ->
            val logs = LogCapture.of(ObjectStorage::class, Level.WARN) {
                assertThatCode { storage.deleteAfterCommit(listOf("a.webp", "b.webp")) { throw failure } }.doesNotThrowAnyException()
            }

            assertThat(s3.deleted).`as`(failure.toString()).isEmpty()
            assertThat(logs).`as`(failure.toString()).anyMatch {
                it.level == Level.WARN && listOf(STORAGE_NAME, "a.webp", "b.webp").all { text -> text in it.message }
            }
        }
    }

    @Test
    fun `커밋 뒤의 사용 확인이 실패해도 커밋은 예외 없이 끝나고 지우지 않는다`() {
        failures().forEach { failure ->
            val checked = CountDownLatch(1)

            assertThatCode {
                transaction().executeWithoutResult {
                    storage.deleteAfterCommit(listOf("a.webp")) {
                        checked.countDown()
                        throw failure
                    }
                }
            }.doesNotThrowAnyException()

            assertThat(checked.await(ARRIVAL_SECONDS, TimeUnit.SECONDS)).`as`(failure.toString()).isTrue()
            assertThat(s3.nextDelete(QUIET_MILLIS)).`as`(failure.toString()).isNull()
        }
    }

    @Test
    fun `첫 묶음의 사용 확인이 실패해도 다음 묶음은 확인하고 지운다`() {
        val keys = keys(1002)
        val asked = CopyOnWriteArrayList<List<String>>()

        failures().forEach { failure ->
            s3.reset()
            asked.clear()

            val logs = LogCapture.of(ObjectStorage::class, Level.WARN) {
                assertThatCode {
                    storage.deleteAfterCommit(keys) { batch ->
                        asked.add(batch)
                        if (keys.first() in batch) throw failure

                        setOf(keys.last())
                    }
                }.doesNotThrowAnyException()
            }

            assertThat(asked.map { it.size }).`as`(failure.toString()).containsExactly(1000, 2)
            assertThat(s3.deleted).`as`(failure.toString()).containsExactly(listOf(keys[1000]))
            assertThat(logs).`as`(failure.toString()).anyMatch { STORAGE_NAME in it.message && keys.first() in it.message }
        }
    }

    @Test
    fun `사용 확인을 주지 않으면 트랜잭션 밖에서는 바로, 안에서는 커밋 뒤에 모든 키를 지운다`() {
        storage.deleteAfterCommit(listOf("a.webp", "b.webp"))
        assertThat(s3.nextDelete()).containsExactlyInAnyOrder("a.webp", "b.webp")

        transaction().executeWithoutResult {
            storage.deleteAfterCommit(listOf("c.webp", "d.webp"))

            assertThat(s3.nextDelete(QUIET_MILLIS)).isNull()
        }
        assertThat(s3.nextDelete()).containsExactlyInAnyOrder("c.webp", "d.webp")
    }

    private fun failures(): List<RuntimeException> = listOf(
        IllegalStateException("테스트가 만든 실패"),
        BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("spec")),
    )

    private fun keys(count: Int): List<String> = List(count) { "k${it.toString().padStart(4, '0')}" }

    private fun transaction(): TransactionTemplate = TransactionTemplate(NoResourceTransactionManager())

    /** 자원 없이 커밋·롤백 동기화만 실행하는 트랜잭션 관리자 */
    private class NoResourceTransactionManager : AbstractPlatformTransactionManager() {

        override fun doGetTransaction(): Any = Any()

        override fun doBegin(transaction: Any, definition: TransactionDefinition) = Unit

        override fun doCommit(status: DefaultTransactionStatus) = Unit

        override fun doRollback(status: DefaultTransactionStatus) = Unit
    }

    /** 가짜 S3를 가리키는 저장소 설정 */
    private data class TestProperties(
        override val endpoint: String,
        override val presignEndpoint: String = "",
        override val region: String = "us-east-1",
        override val bucket: String = "test-bucket",
        override val accessKey: String = "test-access-key",
        override val secretKey: String = "test-secret-key",
        override val pathStyle: Boolean = true,
        override val allowDefaultCredentials: Boolean = false,
        override val apiCallTimeout: Duration = Duration.ofSeconds(60),
        override val apiCallAttemptTimeout: Duration = Duration.ofSeconds(30),
    ) : ObjectStorageProperties

    companion object {

        private const val STORAGE_NAME = "InUseSpecStorage"
        private const val QUIET_MILLIS = 300L
        private const val ARRIVAL_SECONDS = 10L
    }
}
