package com.media.bus.app.security

import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/** 운영에서 DB 접속 계정(DB_USERNAME)이 없으면 DB·Redis에 접속하기 전에 시작을 멈춘다 */
@Component
@Profile("prod")
class RequiredDatabaseUsernameCheck : BeanFactoryPostProcessor {

    override fun postProcessBeanFactory(beanFactory: ConfigurableListableBeanFactory) {
        beanFactory
            .getBean(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME, Environment::class.java)
            .getRequiredProperty("spring.datasource.username")
    }
}
