package com.media.bus.app.support

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.jdbc.datasource.DelegatingDataSource
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/** 앱의 DataSource를 [SqlRecordingDataSource]로 감싼다. 테스트 클래스에 @Import로 넣는다 */
class SqlRecordingPostProcessor : BeanPostProcessor {

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is DataSource && bean !is SqlRecordingDataSource) SqlRecordingDataSource(bean) else bean
}

/** 기록하는 동안 연결에서 준비한 SQL 문장을 모으는 DataSource */
class SqlRecordingDataSource(
    target: DataSource,
) : DelegatingDataSource(target) {

    private val recording = AtomicBoolean(false)
    private val statements = ConcurrentLinkedQueue<String>()

    override fun getConnection(): Connection = recorded(super.getConnection())

    override fun getConnection(username: String, password: String): Connection = recorded(super.getConnection(username, password))

    /** [block]을 실행하는 동안 준비한 SQL 문장을 순서대로 돌려준다 */
    fun record(block: () -> Unit): List<String> {
        statements.clear()
        recording.set(true)

        try {
            block()
        } finally {
            recording.set(false)
        }

        return statements.toList()
    }

    private fun recorded(connection: Connection): Connection =
        Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
            val sql = args?.firstOrNull()
            if (recording.get() && method.name in PREPARING && sql is String) statements.add(sql)

            try {
                method.invoke(connection, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as Connection

    companion object {

        private val PREPARING = setOf("prepareStatement", "prepareCall")
    }
}
