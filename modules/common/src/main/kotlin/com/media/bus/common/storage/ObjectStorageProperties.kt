package com.media.bus.common.storage

import java.time.Duration

/**
 * ## S3 호환 객체 저장소 접속 설정
 *
 * 모듈마다 자기 `@ConfigurationProperties` 클래스(`content.storage`, `campaign.storage` 등)가 이 인터페이스를 구현한다.
 * 설정 키를 모듈별로 평평하게 유지하려고 data class 중첩 대신 인터페이스로 둔다.
 *
 * - `accessKey`·`secretKey`를 **둘 다 비우면** SDK 기본 자격 증명 체인(EC2 인스턴스 역할, ECS 작업 역할, 환경변수 등)을 쓴다.
 *   운영은 이 방식으로 액세스 키 없이 접근한다.
 * - 둘 중 하나만 채우면 설정 실수로 보고 `configured`가 `false`가 된다. 의도하지 않은 자격 증명으로 붙는 것을 막는다.
 * - `allowDefaultCredentials`가 `false`면 키가 비었을 때도 `configured`가 `false`다. 로컬 프로필이 이 값을 끈다.
 *   로컬 `.env`에 키를 빈 값으로 적으면 기본 체인이 개발자의 실제 AWS 키(`~/.aws`, 환경변수)로 로컬 RustFS에 서명해
 *   키 ID가 로컬 서버로 나가기 때문이다.
 * - `presignEndpoint`는 서버가 접속하는 주소와 브라우저가 쓸 주소가 다를 때(로컬 compose의 `rustfs:9000` / `localhost:9000`)만 지정한다.
 */
interface ObjectStorageProperties {

    val endpoint: String
    val presignEndpoint: String
    val region: String
    val bucket: String
    val accessKey: String
    val secretKey: String
    val pathStyle: Boolean

    /** 키가 비었을 때 SDK 기본 자격 증명 체인을 써도 되는지(운영 `true`, 로컬 `false`) */
    val allowDefaultCredentials: Boolean

    /** 저장소 호출 1건(재시도 포함) 상한 */
    val apiCallTimeout: Duration

    /** 저장소 호출 1회 시도 상한 */
    val apiCallAttemptTimeout: Duration

    /** presigned URL에 쓰는 주소. 비어 있으면 `endpoint`와 같다. */
    val browserEndpoint: String
        get() = presignEndpoint.ifBlank { endpoint }

    /** 정적 키 없이 기본 자격 증명 체인을 쓰는지 */
    val usesDefaultCredentials: Boolean
        get() = accessKey.isBlank() && secretKey.isBlank()

    /**
     * 저장소를 쓸 수 있을 만큼 설정됐는지.
     *
     * 주소와 버킷이 있어야 한다. 키는 둘 다 있거나, 둘 다 없고 기본 체인이 허용될 때만 통과한다.
     * 모듈은 이 값이 `false`면 호출 전에 자기 결과 코드(예: `W0016`)로 거절해, 설정이 없어도 앱은 기동한다.
     */
    val configured: Boolean
        get() {
            if (endpoint.isBlank() || bucket.isBlank()) return false

            return when {
                accessKey.isNotBlank() && secretKey.isNotBlank() -> true
                usesDefaultCredentials -> allowDefaultCredentials
                else -> false
            }
        }
}
