package com.media.bus.stop.client

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.stop.dto.external.SeoulBusStopApiResponse
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.result.StopResult
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.net.http.HttpClient

/** 서울 열린데이터광장 버스 정류소 공공 API 클라이언트. 응답의 Content-Encoding이 잘못돼 있어 이를 무시하는 JDK 클라이언트로 고정한다. */
@Component
@EnableConfigurationProperties(SeoulApiProperties::class)
class SeoulBusApiClient(
    properties: SeoulApiProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val apiKey: String = properties.key

    val pageSize: Int = PAGE_SIZE

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(properties.baseUrl)
        .requestFactory(requestFactory(properties))
        .build()

    /** 전체 정류소 수를 조회한다 (1건만 요청해 totalCount 추출) */
    fun fetchTotalCount(): Int = callBody(1, 1).totalCount

    /** startIndex ~ endIndex 범위의 정류소 목록을 조회한다 (1-based index) */
    fun fetchStops(startIndex: Int, endIndex: Int): List<SeoulBusStopRow> =
        callBody(startIndex, endIndex).rows ?: emptyList()

    private fun callBody(start: Int, end: Int): SeoulBusStopApiResponse.Body {
        log.debug("서울 공공 API 호출: start={}, end={}", start, end)

        val response = request(start, end)
            ?: throw ServiceException(StopResult.SEOUL_API_PARSE_FAIL)

        val body = response.busStopInfo
            ?: throw ServiceException(StopResult.SEOUL_API_PARSE_FAIL)

        body.result?.let { result ->
            if (!result.isSuccess()) {
                log.error("[SeoulBusApiClient] 서울 공공 API 오류: code={}, message={}", result.code, result.message)
                throw ServiceException(StopResult.SEOUL_API_ERROR)
            }
        }

        return body
    }

    /** 호출 주소에 API 키가 들어가므로, 주소가 담긴 원래 예외는 로그와 원인에 넘기지 않고 상태 코드나 예외 종류만 남긴다. */
    private fun request(start: Int, end: Int): SeoulBusStopApiResponse? =
        try {
            restClient.get()
                .uri("/{apiKey}/json/busStopLocationXyInfo/{start}/{end}/", apiKey, start, end)
                .retrieve()
                .body(SeoulBusStopApiResponse::class.java)
        } catch (e: RestClientResponseException) {
            log.error("[SeoulBusApiClient] 서울 공공 API 응답 오류: status={}, start={}, end={}", e.statusCode.value(), start, end)
            throw ServiceException(StopResult.SEOUL_API_ERROR)
        } catch (e: RestClientException) {
            log.error(
                "[SeoulBusApiClient] 서울 공공 API 호출 실패: cause={}, start={}, end={}",
                (e.cause ?: e).javaClass.simpleName,
                start,
                end,
            )
            throw ServiceException(StopResult.SEOUL_API_ERROR)
        }

    companion object {

        private const val PAGE_SIZE = 1000

        /** 연결 제한과, 본문을 끝까지 받는 데 걸리는 읽기 제한을 설정값으로 건다. */
        private fun requestFactory(properties: SeoulApiProperties): JdkClientHttpRequestFactory {
            val httpClient = HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build()

            return JdkClientHttpRequestFactory(httpClient).apply { setReadTimeout(properties.readTimeout) }
        }
    }
}
