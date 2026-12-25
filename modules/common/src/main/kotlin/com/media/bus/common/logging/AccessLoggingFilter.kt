package com.media.bus.common.logging

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingRequestWrapper
import org.springframework.web.util.ContentCachingResponseWrapper
import org.springframework.web.util.UrlPathHelper

/**
 * ## HTTP 요청/응답 액세스 로그 필터
 *
 * 요청 진입 시 `START` 한 줄, 완료 시 `ACCESS` 한 줄(INFO)을 남긴다.
 * `ACCESS` 는 예외 발생 여부와 무관하게(`finally` 블록) 응답 코드와 소요 시간을 기록한다.
 * 동시 요청이 콘솔에 섞여도 MDC `[req:...]` 로 묶으면 한 요청의 `START ~ ACCESS` 흐름이 시간순으로 보인다.
 *
 * 출력 포맷:
 *   `START POST /api/v1/reservation`                                           (요청 진입)
 *   `ACCESS POST /api/v1/reservation -> 200 (12ms) ip=203.0.113.7`             (성공: 본문 미기록)
 *   `ACCESS POST /api/v1/reservation -> 400 (12ms) ip=... req={...} res={"code":"...","message":"..."}`  (에러: 본문 기록)
 *   `ACCESS GET /api/v1/admin/users/search?keyword=*** -> 400 (12ms) ip=...`   (개인정보 경로: 쿼리 값과 본문 미기록)
 *   `ACCESS GET /api/v1/stop -> 200 (1840ms) ip=... SLOW`                      (느린 요청: WARN)
 *   `ACCESS GET /api/v1/member/me -> EXCEPTION(RedisConnectionFailureException) (3ms) ip=...`  (예외가 필터 밖으로 나감)
 *
 * ### 상태 코드 대신 `EXCEPTION(...)`을 남기는 경우
 * 예외가 이 필터 밖으로 빠져나가면 응답 상태가 아직 정해지지 않아 기본값 200이 읽힌다. 실제 응답(예: 세션 저장소 장애의 503)은
 * 더 바깥 필터가 쓰므로, 200으로 잘못 남기지 않도록 예외 종류를 대신 남긴다.
 * 처리는 200으로 끝났지만 본문을 실제로 쓰다 예외가 난 경우도 같다. Spring Session은 본문이 다 써지는 순간 세션을 저장하므로,
 * 이때 세션 저장소가 끊기면 응답은 503이 된다. 그래서 본문을 먼저 쓰고 `ACCESS`를 남긴다(소요 시간에 응답 전송이 들어간다).
 * 본문이 없는 응답은 이 필터 밖에서 세션이 저장되어 잡지 못한다.
 *
 * ### 느린 요청
 * 소요 시간이 [SLOW_THRESHOLD_MS] 이상이면 같은 줄을 WARN으로 올리고 끝에 `SLOW`를 붙인다. 수준만으로 걸러 볼 수 있다.
 *
 * ### 클라이언트 IP
 * `ip=`는 `request.remoteAddr`다. 신뢰하는 프록시(`TRUSTED_PROXIES`)가 넘긴 `X-Forwarded-For`만 반영된 값이라 위조되지 않는다.
 * 로그인 대입이나 요청 폭주의 출처를 접근 로그만으로 찾기 위해 남긴다.
 *
 * ### 본문 기록 정책 (비용 제어)
 * 단일 호스트 + 저예산 운영 환경을 고려하여, 성공 응답 본문은 평소 기록하지 않는다.
 * 본문은 **다음 두 조건 중 하나일 때만** `req=`/`res=`로 남긴다.
 *   1. **HTTP 상태 >= 400** — 실패는 원인 추적을 위해 항상 본문을 남긴다.
 *   2. **본 로거가 DEBUG 레벨** — 평상시엔 OFF, 조사할 때만 켠다(무재배포 토글).
 *      `POST /actuator/loggers/com.media.bus.common.logging.AccessLoggingFilter {"configuredLevel":"DEBUG"}`
 * 그 외 성공 응답은 `ACCESS ... -> 200 (ms)` 한 줄만 남겨 로그량/디스크/PII 노출을 최소화한다.
 *
 * ### 개인정보 경로
 * 이름·연락처·이메일·상담 메모·문의 내용이 오가는 경로는 4xx 이거나 DEBUG 여도 요청·응답 본문을 남기지 않고,
 * 쿼리스트링은 키만 남기고 값을 모두 `***`로 바꾼다. 하위 경로도 같다([isPersonalDataPath]).
 *   - `/api/v1/auth` (가입·로그인·비밀번호 재설정), `/api/v1/member` (내 정보·아이디 찾기)
 *   - `/api/v1/admin/members`·`/api/v1/admin/admins`·`/api/v1/admin/users` (관리자의 회원 조회 — 검색어가 이름·이메일이다)
 *   - `/api/v1/admin/contract` (응답에 매니저 아이디·이메일), `/api/v1/admin/reservation` (상담 메모)
 *   - `/api/v1/admin/sales` (판매자 검색어가 아이디·이메일·이름이다)
 *   - `/api/v1/admin/commission` (수수료 요율과 변경 사유), `/api/v1/contract` (내 계약의 이름과 금액)
 *   - `/api/v1/content/inquiry`·`/api/v1/admin/content/inquiry` (온라인 문의)
 *   - `/api/v1/partner` (파트너의 부킹 신청 — 광고주 이름과 메모가 오간다)
 *   - `/api/v1/admin/stop/grade-tables`·`/api/v1/admin/stop/route-file` (등급표와 노선정류소 파일 줄)
 *
 * 실패 원인은 `ExceptionAdvisor`가 같은 `[req:...]`로 남기는 결과 코드로 찾는다.
 * (ACCESS 라인 자체는 항상 INFO로 남으므로, 토글과 무관하게 모든 요청의 진입/상태/지연은 추적된다.)
 * 개인정보를 주고받는 API를 새로 만들면 [PERSONAL_DATA_PATHS]에 추가한다.
 *
 * 보안 처리:
 *   - 필드명에 `password`·`token`이 들어간 필드(`newPassword`, `currentPassword`, `accessToken`, `refreshToken` 등)는
 *     JSON/폼/쿼리스트링 어디에 있든 `***`로 마스킹(대소문자 무시). 규칙은 [LogMasker]에 있다
 *   - 요청/응답 본문은 각각 최대 2KB까지만 잘라서 기록 (대용량 페이로드로 인한 로그 폭증 방지)
 *   - `multipart/...`, `application/octet-stream` 등 바이너리 콘텐츠 타입은 본문 로깅 제외
 *   - 응답은 JSON/텍스트 계열만 본문을 기록한다 (파일 다운로드 등 바이너리 스트림 보호)
 *
 * 응답 본문 캡처:
 *   [ContentCachingResponseWrapper]로 응답을 감싸 컨트롤러가 쓴 바이트를 버퍼에 보관한 뒤,
 *   로그에 쓸 조각을 뽑고 **반드시 `copyBodyToResponse()`로 실제 응답에 다시 흘려보낸다**.
 *   (이 호출을 빼면 클라이언트로 본문이 전송되지 않으니 주의)
 *   주의: 응답 본문은 (기록 여부와 무관하게) 요청 처리 동안 메모리에 버퍼링된다 — in-flight 요청당 일시적이며
 *   `copyBodyToResponse()` 직후 해제된다. 알려진 대용량/스트리밍 엔드포인트는 [shouldNotFilter]에 추가해 제외할 것.
 *
 * MDC(`requestId`, `memberId`)는 [MdcLoggingFilter]가 먼저 주입한 값을
 * 그대로 사용한다. 따라서 본 필터의 order는 [MdcLoggingFilter]보다 커야 한다.
 *
 * 헬스체크/Actuator 트래픽은 로그 노이즈를 줄이기 위해 제외한다.
 */
class AccessLoggingFilter : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(AccessLoggingFilter::class.java)
    private val pathHelper = UrlPathHelper()

    companion object {

        private const val ACCESS_FORMAT = "ACCESS {} {} -> {} ({}ms) ip={}{}{}{}"
        private const val MAX_BODY_LENGTH = 2048
        private const val MAX_CAUSE_DEPTH = 10

        /** 이 시간(ms) 이상 걸린 요청은 WARN으로 남긴다. */
        const val SLOW_THRESHOLD_MS = 1000L

        // 본문(요청·응답)과 쿼리 값을 로그에 남기지 않을 경로. 정확히 같거나 그 하위 경로면 해당한다.
        private val PERSONAL_DATA_PATHS = listOf(
            "/api/v1/auth",
            "/api/v1/member",
            "/api/v1/admin/members",
            "/api/v1/admin/admins",
            "/api/v1/admin/users",
            "/api/v1/admin/contract",
            "/api/v1/admin/reservation",
            "/api/v1/admin/sales",
            "/api/v1/admin/commission",
            "/api/v1/contract",
            "/api/v1/content/inquiry",
            "/api/v1/admin/content/inquiry",
            "/api/v1/partner",
            "/api/v1/admin/stop/grade-tables",
            "/api/v1/admin/stop/route-file",
        )

        /** 디코딩된 [path]가 개인정보를 주고받는 경로인지 판단한다. 정확히 같거나 그 하위 경로면 해당한다. */
        fun isPersonalDataPath(path: String): Boolean = PERSONAL_DATA_PATHS.any { path == it || path.startsWith("$it/") }

        // 본문이 있을 수 있는 메서드만 요청 본문 캐싱 대상
        private val METHODS_WITH_BODY = setOf("POST", "PUT", "PATCH")

        // 응답 본문을 기록할 콘텐츠 타입(텍스트 계열) 접두사. 그 외(이미지/바이너리/스트림)는 제외.
        private val LOGGABLE_RESPONSE_TYPES = listOf("application/json", "text/", "application/xml")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        // 본문 캐싱이 필요한 요청에만 wrapper를 씌워 메모리 부담을 최소화한다.
        // 컨트롤러가 InputStream을 1회 읽고 나면 원본은 비므로, 로깅 측에서 본문을 보려면 캐싱 필수.
        // cacheLimit: 본문 캐싱 최대 바이트. 로그 노출 한도와 일치시켜 불필요한 메모리 보유를 막는다.
        val personalData = isPersonalDataPath(request)
        val wrappedRequest =
            if (!personalData && shouldCacheRequestBody(request)) ContentCachingRequestWrapper(request, MAX_BODY_LENGTH) else null
        val effectiveRequest: HttpServletRequest = wrappedRequest ?: request

        // 응답은 본문을 읽으려면 항상 캐싱해야 한다 (컨트롤러가 쓴 직후엔 OutputStream으로 흘러가 버림).
        val wrappedResponse = ContentCachingResponseWrapper(response)

        // 요청 진입 마커. 동시 요청이 콘솔에 섞여도 `[req:...]` 로 묶으면 START~ACCESS 구간이 명확해진다.
        // (ACCESS 는 소요시간/상태를 측정해 finally 에서 마지막에 남으므로, 시작 지점은 별도 마커가 필요)
        val path = buildPath(request, personalData)
        log.info("START {} {}", request.method, path)

        val startNanos = System.nanoTime()
        var escaped: Throwable? = null

        try {
            filterChain.doFilter(effectiveRequest, wrappedResponse)
        } catch (e: Throwable) {
            escaped = e

            throw e
        } finally {
            val status = wrappedResponse.status

            // 본문 기록 여부: 에러(>=400)이거나 DEBUG 토글이 켜졌을 때만. 평상시 성공은 한 줄만.
            // 응답을 복사하면 버퍼가 비므로 로그에 쓸 조각을 먼저 뽑아 둔다.
            val includeBody = !personalData && (status >= 400 || escaped != null || log.isDebugEnabled)
            val reqSnippet = if (includeBody) wrappedRequest?.let { extractRequestBody(it) }.orEmpty() else ""
            val resSnippet = if (includeBody) extractResponseBody(wrappedResponse) else ""

            try {
                // 캐싱된 응답 본문을 실제 응답으로 복사한다. 누락 시 클라이언트가 빈 본문을 받게 되므로 필수.
                wrappedResponse.copyBodyToResponse()
            } catch (e: Throwable) {
                val handlingFailure = escaped

                if (handlingFailure == null) {
                    escaped = e

                    throw e
                }

                // 처리 중 난 예외가 원인이므로 그 예외를 내보내고, 쓰다 난 예외는 딸려 보낸다.
                if (handlingFailure !== e) handlingFailure.addSuppressed(e)
            } finally {
                // 예외가 빠져나가면 상태가 아직 기본값(200)이다. 실제 응답은 바깥 필터가 쓰므로 예외 종류를 대신 남긴다.
                val outcome = escaped?.let { "EXCEPTION(${rootCauseOf(it).javaClass.simpleName})" } ?: status.toString()

                logAccess(request, path, outcome, (System.nanoTime() - startNanos) / 1_000_000, reqSnippet, resSnippet)
            }
        }
    }

    /** `ACCESS` 한 줄을 남긴다. 느린 요청은 WARN으로 올리고 끝에 `SLOW`를 붙인다. */
    private fun logAccess(
        request: HttpServletRequest,
        path: String,
        outcome: String,
        elapsedMs: Long,
        reqSnippet: String,
        resSnippet: String,
    ) {
        val slow = elapsedMs >= SLOW_THRESHOLD_MS
        val arguments = arrayOf(
            request.method,
            path,
            outcome,
            elapsedMs,
            request.remoteAddr,
            if (reqSnippet.isBlank()) "" else " req=$reqSnippet",
            if (resSnippet.isBlank()) "" else " res=$resSnippet",
            if (slow) " SLOW" else "",
        )

        if (slow) log.warn(ACCESS_FORMAT, *arguments) else log.info(ACCESS_FORMAT, *arguments)
    }

    /** 서블릿 예외로 감싸여 있으면 안쪽 원인을 꺼낸다. 로그에는 무엇 때문에 실패했는지가 남아야 한다. */
    private fun rootCauseOf(error: Throwable): Throwable =
        generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH).last()

    /**
     * 헬스체크/모니터링 엔드포인트는 제외한다.
     */
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val uri = request.requestURI ?: return false

        return uri.startsWith("/actuator") || uri.startsWith("/health")
    }

    /**
     * 개인정보가 오가는 경로라 DEBUG·4xx 에서도 본문과 쿼리 값을 기록하지 않는지 판단한다.
     *
     * 컨테이너는 `%61uth`를 `auth`로 풀어 같은 컨트롤러로 보내므로, 인증 필터와 같은 방법으로 푼 경로를 본다.
     * 풀 수 없는 경로는 무엇인지 알 수 없으므로 개인정보 경로로 본다.
     */
    private fun isPersonalDataPath(request: HttpServletRequest): Boolean {
        if (request.requestURI == null) return false

        return try {
            isPersonalDataPath(pathHelper.getPathWithinApplication(request))
        } catch (_: IllegalArgumentException) {
            true
        }
    }

    /**
     * 요청 본문을 캐싱할 가치가 있는 요청인지 판단.
     *
     * - GET/DELETE/HEAD/OPTIONS: 본문이 없거나 의미 없음
     * - multipart/octet-stream: 파일 업로드 등 대용량 바이너리 → 메모리 폭증 위험
     */
    private fun shouldCacheRequestBody(request: HttpServletRequest): Boolean {
        if (request.method.uppercase() !in METHODS_WITH_BODY) return false
        val contentType = request.contentType?.lowercase().orEmpty()

        return !contentType.startsWith("multipart/") &&
            !contentType.startsWith("application/octet-stream")
    }

    /**
     * 캐싱된 요청 본문에서 마스킹된 스니펫을 추출한다.
     *
     * 컨트롤러가 InputStream을 읽은 시점에만 [ContentCachingRequestWrapper]가 바이트를 보유한다.
     * (필터 체인이 끝난 finally 시점에 호출되므로 통상 채워져 있음)
     */
    private fun extractRequestBody(wrapper: ContentCachingRequestWrapper): String =
        snippetOf(wrapper.contentAsByteArray)

    /**
     * 캐싱된 응답 본문에서 마스킹된 스니펫을 추출한다.
     * JSON/텍스트 계열 콘텐츠 타입만 기록하여 바이너리 스트림(파일 다운로드 등)을 보호한다.
     */
    private fun extractResponseBody(wrapper: ContentCachingResponseWrapper): String {
        val contentType = wrapper.contentType?.lowercase().orEmpty()
        if (LOGGABLE_RESPONSE_TYPES.none { contentType.startsWith(it) }) return ""

        return snippetOf(wrapper.contentAsByteArray)
    }

    /**
     * 바이트 본문을 한 줄 + 마스킹 + 길이 제한된 로그 스니펫으로 변환하는 공통 로직.
     * 요청/응답 본문이 동일한 규칙으로 처리되도록 하나로 모았다.
     */
    private fun snippetOf(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        // Content-Type에 charset이 없으면 서블릿 기본값(ISO-8859-1)이 반환되어 한글이 깨지므로 항상 UTF-8로 고정
        val raw = String(bytes, Charsets.UTF_8)

        // 줄바꿈/탭은 한 줄 로그로 흡수되어야 가독성이 좋음
        val singleLine = raw.replace(Regex("\\s+"), " ").trim()
        val masked = LogMasker.maskSensitive(singleLine)

        return if (masked.length > MAX_BODY_LENGTH) {
            masked.substring(0, MAX_BODY_LENGTH) + "...(truncated)"
        } else {
            masked
        }
    }

    /** 로그에 찍을 경로. 경로는 클라이언트가 보낸 원문 그대로 둔다. */
    private fun buildPath(request: HttpServletRequest, personalData: Boolean): String {
        val uri = request.requestURI
        val query = request.queryString
        if (query.isNullOrBlank()) return uri

        return "$uri?${if (personalData) LogMasker.maskAllQueryValues(query) else LogMasker.maskQueryString(query)}"
    }
}
