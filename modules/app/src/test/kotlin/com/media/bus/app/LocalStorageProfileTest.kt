package com.media.bus.app

import com.media.bus.campaign.storage.CampaignStorageProperties
import com.media.bus.content.storage.ContentStorageProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration

/** 로컬 프로필의 저장소 설정이 개발자의 실제 AWS 자격 증명으로 넘어가지 않는지 확인한다 */
@DisplayName("로컬 저장소 설정")
class LocalStorageProfileTest {

    @Configuration
    class EmptyConfig

    @Test
    fun `로컬에서 저장소 키를 빈 값으로 주면 기본 자격 증명 체인 대신 미설정으로 본다`() {
        run(
            "local",
            "--LOCAL_CONTENT_STORAGE_ACCESS_KEY=",
            "--LOCAL_CONTENT_STORAGE_SECRET_KEY=",
            "--LOCAL_CAMPAIGN_STORAGE_ACCESS_KEY=",
            "--LOCAL_CAMPAIGN_STORAGE_SECRET_KEY=",
        ).use {
            val binder = Binder.get(it.environment)
            val content = binder.bindOrCreate("content.storage", ContentStorageProperties::class.java)
            val campaign = binder.bindOrCreate("campaign.storage", CampaignStorageProperties::class.java)

            assertThat(content.usesDefaultCredentials).isTrue()
            assertThat(content.configured).isFalse()
            assertThat(campaign.usesDefaultCredentials).isTrue()
            assertThat(campaign.configured).isFalse()
        }
    }

    @Test
    fun `운영 기본 설정은 키가 비면 기본 자격 증명 체인을 허용하고 S3 서울 리전을 쓴다`() {
        run("default").use {
            val binder = Binder.get(it.environment)
            val content = binder.bindOrCreate("content.storage", ContentStorageProperties::class.java)
            val campaign = binder.bindOrCreate("campaign.storage", CampaignStorageProperties::class.java)

            assertThat(content.allowDefaultCredentials).isTrue()
            assertThat(campaign.allowDefaultCredentials).isTrue()
            assertThat(content.region).isEqualTo("ap-northeast-2")
            assertThat(campaign.region).isEqualTo("ap-northeast-2")
        }
    }

    private fun run(profile: String, vararg args: String): ConfigurableApplicationContext =
        SpringApplicationBuilder(EmptyConfig::class.java)
            .web(WebApplicationType.NONE)
            .profiles(profile)
            .run(*args)
}
