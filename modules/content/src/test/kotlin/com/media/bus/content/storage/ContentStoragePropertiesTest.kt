package com.media.bus.content.storage

import com.media.bus.common.storage.ObjectStorageClientFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider

/** 이미지 저장소 설정 완료 판정과 자격 증명 선택 */
class ContentStoragePropertiesTest {

    private val properties = ContentStorageProperties(
        endpoint = "https://s3.ap-northeast-2.amazonaws.com",
        region = "ap-northeast-2",
        bucket = "test-images",
        publicBaseUrl = "https://img.example.test",
    )

    @Test
    fun `키를 비우면 기본 자격 증명 체인으로 설정된 것으로 본다`() {
        assertThat(properties.configured).isTrue()
        assertThat(ObjectStorageClientFactory.credentialsProvider(properties)).isInstanceOf(DefaultCredentialsProvider::class.java)
    }

    @Test
    fun `로컬처럼 기본 체인을 끄면 키가 빈 설정은 설정되지 않은 것으로 본다`() {
        assertThat(properties.copy(allowDefaultCredentials = false).configured).isFalse()
    }

    @Test
    fun `region 기본값은 S3 서울 리전이다`() {
        assertThat(ContentStorageProperties().region).isEqualTo("ap-northeast-2")
    }

    @Test
    fun `공개 주소가 없으면 설정되지 않은 것으로 본다`() {
        assertThat(properties.copy(publicBaseUrl = "").configured).isFalse()
    }

    @Test
    fun `키를 하나만 채우면 설정되지 않은 것으로 본다`() {
        assertThat(properties.copy(accessKey = "test-access-key").configured).isFalse()
    }
}
