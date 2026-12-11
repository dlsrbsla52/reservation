package com.media.bus.app.security

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.session.config.annotation.web.http.EnableSpringHttpSession
import java.util.concurrent.ConcurrentHashMap

/** Valkey 없이 앱을 띄우는 OpenAPI 문서 생성과 테스트 전용 세션 설정. 운영에서는 켜지 않는다. */
@Configuration
@ConditionalOnProperty("app.session.in-memory", havingValue = "true")
@EnableSpringHttpSession
class InMemorySessionConfig {

    @Bean
    fun inMemorySessionRepository(): FindByIndexNameSessionRepository<MapSession> = InMemorySessionRepository()
}

/** 서버 메모리에 세션을 두는 저장소 */
private class InMemorySessionRepository : FindByIndexNameSessionRepository<MapSession> {

    private val unsaved = ConcurrentHashMap.newKeySet<String>()
    private val sessions = ConcurrentHashMap<String, MapSession>()

    override fun createSession(): MapSession = MapSession().also { unsaved.add(it.id) }

    /** 지워진 세션은 처리 중이던 요청이 저장해도 되살리지 않는다(Redis 저장소와 같은 동작). */
    override fun save(session: MapSession) {
        if (unsaved.remove(session.id)) sessions[session.id] = MapSession(session)
        else sessions.computeIfPresent(session.id) { _, _ -> MapSession(session) }
    }

    override fun findById(id: String): MapSession? = sessions[id]?.takeUnless { it.isExpired }?.let(::MapSession)

    override fun deleteById(id: String) {
        sessions.remove(id)
    }

    override fun findByIndexNameAndIndexValue(indexName: String, indexValue: String): Map<String, MapSession> =
        sessions.filterValues { !it.isExpired && it.getAttribute<Any>(indexName) == indexValue }
}
