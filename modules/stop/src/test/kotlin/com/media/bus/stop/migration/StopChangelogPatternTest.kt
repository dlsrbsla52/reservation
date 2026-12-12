package com.media.bus.stop.migration

import com.media.bus.stop.region.support.RegionCodes
import com.media.bus.stop.support.StopIdentity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** stop changelog 속성의 정류장 키 정규식이 `StopIdentity`와 같고 changelog가 쓰는 속성이 모두 정의돼 있는지 확인한다 */
class StopChangelogPatternTest {

    private val master = resource(MASTER)
    private val properties = PROPERTY.findAll(master).associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun `changelog 속성의 정류장 키 정규식은 StopIdentity 패턴 앞뒤에 고정 기호를 붙인 값이다`() {
        assertThat(properties["stop.stopIdPattern"]).isEqualTo("^${StopIdentity.STANDARD_STOP_ID_PATTERN}$")
        assertThat(properties["stop.arsNoPattern"]).isEqualTo("^${StopIdentity.ARS_NO_PATTERN}$")
    }

    @Test
    fun `changelog 속성의 지역 코드 정규식은 RegionCodes 패턴 앞뒤에 고정 기호를 붙인 값이다`() {
        assertThat(properties["stop.sidoCodePattern"]).isEqualTo("^${RegionCodes.SIDO_CODE_PATTERN}$")
        assertThat(properties["stop.sigunguCodePattern"]).isEqualTo("^${RegionCodes.SIGUNGU_CODE_PATTERN}$")
    }

    @Test
    fun `stop changelog 가 쓰는 속성은 모두 master 에 정의돼 있어 치환되지 않은 채 실행되지 않는다`() {
        val used = INCLUDE.findAll(master)
            .map { it.groupValues[1] }
            .flatMap { file -> REFERENCE.findAll(resource(file).replace(COMMENT, "")).map { it.groupValues[1] } }
            .toSet()

        assertThat(used).contains("stop.arsNoPattern", "stop.sidoCodePattern", "stop.sigunguCodePattern")
        assertThat(properties.keys).containsAll(used)
    }

    private fun resource(path: String): String = checkNotNull(javaClass.getResource(path)).readText(Charsets.UTF_8)

    companion object {

        private const val MASTER = "/db/changelog/stop/db.changelog-master.xml"
        private val PROPERTY = Regex("""<property\s+name="([^"]+)"\s+value="([^"]*)"\s*/>""")
        private val INCLUDE = Regex("""<include\s+file="([^"]+)"\s*/>""")
        private val REFERENCE = Regex("""\$\{([^}:]+)}""")
        private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    }
}
