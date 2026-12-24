package com.media.bus.common.web.advisor

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.isStoreUnavailable
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.response.ErrorView
import io.github.resilience4j.bulkhead.BulkheadFullException
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.QueryTimeoutException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.transaction.TransactionException
import org.springframework.web.ErrorResponse
import org.springframework.web.HttpMediaTypeNotAcceptableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.resource.NoResourceFoundException
import tools.jackson.databind.exc.InvalidFormatException
import java.sql.SQLException

/**
 * ## 중앙 집중 예외 처리기
 *
 * 모든 예외는 `ErrorView.of`를 거쳐 같은 모양의 응답이 된다.
 */
@ControllerAdvice
class ExceptionAdvisor {

    private val log = LoggerFactory.getLogger(ExceptionAdvisor::class.java)

    /**
     * Bulkhead 동시 요청 한도 초과 시 429 Too Many Requests로 응답.
     *
     * DB 커넥션 풀 고갈 방지를 위한 `TransactionalBulkheadAspect`가 퍼밋을 거부할 때 발생한다.
     * 클라이언트는 잠시 대기 후 재시도해야 하며, `Retry-After: 1` 헤더로 최소 대기 시간을 안내한다.
     *
     * 요청을 몰아 보내면 클라이언트가 반복해서 만들 수 있으므로 스택트레이스 없이 `log.warn`으로 남긴다.
     * 모듈 경계를 넘은 같은 상황(`callProvider`가 `BusinessException`으로 바꾼 것)도 WARN이라 수준이 같다.
     * 어느 Bulkhead가 찼는지는 예외 메시지에 이름이 들어 있어 그대로 남긴다.
     */
    @ExceptionHandler(BulkheadFullException::class)
    fun bulkheadFullHandler(request: HttpServletRequest, error: BulkheadFullException): ResponseEntity<ErrorView> {
        log.warn("bulkheadFullHandler: {} {} -> {}", request.method, request.requestURI, error.message)

        return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, CommonResult.BULKHEAD_FULL, null, request)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun validationHandler(request: HttpServletRequest, error: MethodArgumentNotValidException): ResponseEntity<ErrorView> {
        val fieldErrors = error.bindingResult.fieldErrors.map { fe ->
            ErrorView.FieldErrorDetail(fe.field, fe.defaultMessage)
        }
        log.warn("validationHandler: {} {} -> {}", request.method, request.requestURI, fieldErrors)

        return buildErrorResponse(HttpStatus.BAD_REQUEST, CommonResult.VALIDATION_FAIL, null, request, fieldErrors)
    }

    /**
     * 요청 본문 역직렬화 실패(400)를 처리한다.
     *
     * 잘못된 enum 값, 숫자/날짜/UUID 형식 오류, 깨진 JSON 등 클라이언트가 보낸 본문을 해석할 수 없을 때 발생한다.
     * 명백한 클라이언트 입력 오류이므로 500이 아닌 400으로 응답하고 `log.warn`으로 기록한다
     * (기술적 오류가 아니므로 모니터링 알람을 발동시키지 않는다).
     * Jackson `InvalidFormatException`이 원인이면 문제 필드와 거부된 값을 함께 안내한다.
     * 거부된 값은 개인정보일 수 있어 응답에만 넣고 로그에는 필드 이름만 남긴다.
     *
     * 본문이 너무 커서 읽기를 멈춘 경우도 Jackson이 이 예외로 감싸므로, 원인을 찾아 413으로 응답한다.
     */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun messageNotReadableHandler(request: HttpServletRequest, error: HttpMessageNotReadableException): ResponseEntity<ErrorView> {
        generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<BusinessException>()
            .firstOrNull { it.result == CommonResult.CONTENT_TOO_LARGE_FAIL }
            ?.let { return baseExceptionHandler(request, it) }

        // 원인이 특정 필드의 형식 오류(InvalidFormatException)면 해당 필드/값을 추출해 안내한다.
        val fieldErrors = (error.cause as? InvalidFormatException)?.let { ife ->
            val field = ife.path.joinToString(".") { it.propertyName ?: "?" }
            listOf(ErrorView.FieldErrorDetail(field, "허용되지 않는 값입니다: ${ife.value}"))
        }
        log.warn("messageNotReadableHandler: {} {} -> {}", request.method, request.requestURI, fieldErrors?.map { it.field })

        return buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            CommonResult.VALIDATION_FAIL,
            "요청 본문을 해석할 수 없습니다.",
            request,
            fieldErrors,
        )
    }

    /**
     * 요청 파라미터 타입 변환 실패(400)를 처리한다.
     *
     * `@RequestParam`/`@PathVariable`에 잘못된 enum·숫자·UUID 값이 전달될 때 발생한다.
     * 명백한 클라이언트 입력 오류이므로 400으로 응답하고 `log.warn`으로 기록한다.
     * 거부된 값은 개인정보일 수 있어 응답에만 넣고 로그에는 파라미터 이름만 남긴다.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun typeMismatchHandler(request: HttpServletRequest, error: MethodArgumentTypeMismatchException): ResponseEntity<ErrorView> {
        val fieldErrors = listOf(ErrorView.FieldErrorDetail(error.name, "허용되지 않는 값입니다: ${error.value}"))
        log.warn("typeMismatchHandler: {} {} -> {}", request.method, request.requestURI, error.name)

        return buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            CommonResult.VALIDATION_FAIL,
            "요청 파라미터 값이 올바르지 않습니다.",
            request,
            fieldErrors,
        )
    }

    /**
     * 필수 요청 파라미터 누락(400).
     *
     * 필수 `@RequestParam`이 빠지면 발생한다. 처리기가 없으면 catch-all이 500으로 응답하므로 400으로 바로잡는다.
     */
    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun missingParameterHandler(request: HttpServletRequest, error: MissingServletRequestParameterException): ResponseEntity<ErrorView> {
        val fieldErrors = listOf(ErrorView.FieldErrorDetail(error.parameterName, "필수 값입니다."))
        log.warn("missingParameterHandler: {} {} -> {}", request.method, request.requestURI, fieldErrors)

        return buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            CommonResult.VALIDATION_FAIL,
            "필수 요청 파라미터가 없습니다.",
            request,
            fieldErrors,
        )
    }

    /**
     * 매핑된 핸들러가 없는 경로(404).
     *
     * Spring MVC는 매핑이 없으면 정적 리소스 처리로 넘기고 `NoResourceFoundException`을 던진다.
     * 처리기가 없으면 catch-all이 500과 ERROR 스택트레이스를 남기므로, 클라이언트 오류로 보고 404·`log.warn`으로 처리한다.
     * 공개 포트에서는 인증 필터가 라우트 prefix 밖 경로를 먼저 404로 끝내므로, 여기 오는 것은 prefix 안의 없는 경로다.
     */
    @ExceptionHandler(NoResourceFoundException::class, NoHandlerFoundException::class)
    fun notFoundHandler(request: HttpServletRequest, error: Exception): ResponseEntity<ErrorView> {
        log.warn("notFoundHandler: {} {}", request.method, request.requestURI)

        return buildErrorResponse(HttpStatus.NOT_FOUND, CommonResult.ROUTE_NOT_FOUND_FAIL, null, request)
    }

    /** 경로는 있지만 메서드가 다른 요청(405). `Allow` 헤더로 허용 메서드를 알린다. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun methodNotSupportedHandler(request: HttpServletRequest, error: HttpRequestMethodNotSupportedException): ResponseEntity<ErrorView> {
        log.warn("methodNotSupportedHandler: {} {}", request.method, request.requestURI)
        val status = HttpStatus.METHOD_NOT_ALLOWED
        val builder = ResponseEntity.status(status)
        error.supportedHttpMethods?.let { builder.allow(*it.toTypedArray()) }

        return builder
            .contentType(MediaType.APPLICATION_JSON)
            .body(ErrorView.of(status, CommonResult.METHOD_NOT_ALLOWED_FAIL, request.servletPath))
    }

    /** 지원하지 않는 `Content-Type`의 요청 본문(415). */
    @ExceptionHandler(HttpMediaTypeNotSupportedException::class)
    fun mediaTypeNotSupportedHandler(request: HttpServletRequest, error: HttpMediaTypeNotSupportedException): ResponseEntity<ErrorView> {
        log.warn("mediaTypeNotSupportedHandler: {} {} contentType={}", request.method, request.requestURI, error.contentType)

        return buildErrorResponse(HttpStatus.UNSUPPORTED_MEDIA_TYPE, CommonResult.UNSUPPORTED_MEDIA_TYPE_FAIL, null, request)
    }

    /**
     * 요청의 `Accept`에 맞는 응답을 만들 수 없음(406).
     *
     * 본문을 쓰는 단계에서 나므로 컨트롤러는 이미 실행된 뒤다.
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException::class)
    fun mediaTypeNotAcceptableHandler(request: HttpServletRequest): ResponseEntity<ErrorView> {
        log.warn("mediaTypeNotAcceptableHandler: {} {}", request.method, request.requestURI)

        return buildErrorResponse(HttpStatus.NOT_ACCEPTABLE, CommonResult.NOT_ACCEPTABLE_FAIL, null, request)
    }

    /**
     * 저장소(Valkey·DB)에 연결하지 못하거나 응답이 늦은 경우(503).
     *
     * 세션을 Valkey에 두므로 장애를 401로 알리면 화면이 로그아웃시킨다. "잠시 후 다시"로 구분해 알린다.
     */
    @ExceptionHandler(DataAccessResourceFailureException::class, QueryTimeoutException::class)
    fun storeUnavailableHandler(request: HttpServletRequest, error: Exception): ResponseEntity<ErrorView> {
        log.error("storeUnavailableHandler.error: {} {}", request.method, request.requestURI, error)

        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, CommonResult.SERVICE_UNAVAILABLE_FAIL, null, request)
    }

    /**
     * DB 오류. 연결 장애면 503, 제약 위반·문법 오류 등은 500이다.
     *
     * Exposed는 연결·실행 실패를 `SQLException`으로, 트랜잭션 시작·커밋 실패를 `TransactionException`으로 던진다.
     * 둘 다 `DataAccessException`이 아니라서 [storeUnavailableHandler]가 직접 받지 못한다.
     */
    @ExceptionHandler(SQLException::class, TransactionException::class)
    fun databaseFailureHandler(request: HttpServletRequest, error: Exception): ResponseEntity<ErrorView> =
        if (isStoreUnavailable(error)) storeUnavailableHandler(request, error) else defaultHandler(request, error)

    /**
     * 권한 없음(403). 권한 없는 요청은 클라이언트가 얼마든지 반복할 수 있으므로 스택트레이스 없이 `log.warn`으로 남긴다.
     *
     * 인증 실패(401)와 같은 이유다. ERROR 스택트레이스로 남기면 반복 요청만으로 로그 보관 용량이 밀려 다른 기록이 사라진다.
     */
    @ExceptionHandler(AccessDeniedException::class)
    fun accessDeniedHandler(request: HttpServletRequest, error: AccessDeniedException): ResponseEntity<ErrorView> {
        log.warn("accessDeniedHandler: {} {}", request.method, request.requestURI)

        return buildErrorResponse(HttpStatus.FORBIDDEN, CommonResult.AUTHORIZATION_FAIL, null, request)
    }

    /**
     * 우리가 던진 예외. 응답 상태는 예외가 갖고 있고, 로그 수준은 그 상태로 정한다.
     *
     * - 4xx: 비밀번호 오류처럼 클라이언트가 반복해서 만들 수 있으므로 스택트레이스 없이 결과 코드만 `log.warn`으로 남긴다.
     *   ERROR 스택트레이스로 남기면 비밀번호 대입 공격만으로 로그 보관 용량이 밀려 다른 기록이 사라진다.
     * - 5xx: 서버 잘못이므로 예외 객체와 함께 `log.error`로 남긴다.
     */
    @ExceptionHandler(BaseException::class)
    fun baseExceptionHandler(request: HttpServletRequest, error: BaseException): ResponseEntity<ErrorView> {
        val status = error.httpStatus

        if (status.is5xxServerError) {
            log.error("baseExceptionHandler.error: {} {} result={}", request.method, request.requestURI, error.result.code, error)
        } else {
            log.warn(
                "baseExceptionHandler: {} {} status={} result={} message={}",
                request.method,
                request.requestURI,
                status.value(),
                error.result.code,
                error.message,
            )
        }

        return buildErrorResponse(status, error.result, null, request)
    }

    /**
     * 전용 처리기가 없는 나머지 예외.
     *
     * Spring이 4xx로 정한 예외(필수 헤더 누락 등)는 그 상태로 응답하고, 그 밖은 모두 500이다.
     * `ErrorResponse`는 `Throwable`이 아닌 인터페이스라 `@ExceptionHandler`에 적을 수 없어 여기서 나눈다.
     */
    @ExceptionHandler(Exception::class)
    fun defaultHandler(request: HttpServletRequest, error: Exception): ResponseEntity<ErrorView> {
        if (error is ErrorResponse && error.statusCode.is4xxClientError) {
            return springClientErrorResponse(request, error.statusCode, error.javaClass.simpleName)
        }

        log.error("defaultHandler.error: {} {}", request.method, request.requestURI, error)

        return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, CommonResult.ERROR, null, request)
    }

    /** 예외 메시지에는 클라이언트가 보낸 값이 들어갈 수 있어 로그에 종류만 남긴다. 표준에 없는 4xx는 400으로 본다. */
    private fun springClientErrorResponse(
        request: HttpServletRequest,
        statusCode: HttpStatusCode,
        errorType: String,
    ): ResponseEntity<ErrorView> {
        val status = HttpStatus.resolve(statusCode.value()) ?: HttpStatus.BAD_REQUEST
        val result = if (status == HttpStatus.BAD_REQUEST) CommonResult.VALIDATION_FAIL else CommonResult.REQUEST_REJECTED_FAIL
        log.warn(
            "springClientError: {} {} status={} result={} type={}",
            request.method,
            request.requestURI,
            status.value(),
            result.code,
            errorType,
        )

        return buildErrorResponse(status, result, null, request)
    }

    /**
     * `Content-Type`을 JSON으로 못 박는다. 비워 두면 요청의 `Accept`에 맞추려다 오류 응답을 쓰는 중에 다시 406이 난다.
     *
     * `Retry-After`는 동시 요청 초과에만 붙인다. 로그인·문의 호출 제한도 429지만 1초 뒤에 풀리지 않는다.
     */
    private fun buildErrorResponse(
        status: HttpStatus,
        result: Result,
        message: String?,
        request: HttpServletRequest,
        errors: List<ErrorView.FieldErrorDetail>? = null,
    ): ResponseEntity<ErrorView> {
        val builder = ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)

        if (result == CommonResult.BULKHEAD_FULL) builder.header(HttpHeaders.RETRY_AFTER, "1")

        return builder.body(ErrorView.of(status, result, request.servletPath, message, errors))
    }
}
