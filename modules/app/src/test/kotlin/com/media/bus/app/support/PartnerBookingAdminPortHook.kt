package com.media.bus.app.support

import com.media.bus.iam.port.PartnerBookingAdminPort
import org.springframework.beans.factory.config.BeanPostProcessor
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.*
import java.util.concurrent.atomic.AtomicReference

/** 업무 예외가 아닌 예외. 건별 처리 중 DB 오류가 난 것처럼 포트 호출에서 던진다 */
class InjectedDatabaseFailure : RuntimeException("테스트가 낸 DB 오류")

/** iam 부킹 관리가 reservation을 부르는 포트를 감싼다. 건별 처리(승인·반려·가부킹 취소·되돌리기·기한 변경)에 failingBookingIds의 부킹이 오면 실제 호출 없이 [InjectedDatabaseFailure]를 던진다. 시그니처에 묶이지 않게 메서드 이름으로 고른다 */
class PartnerBookingAdminPortHook : BeanPostProcessor {

    @Volatile
    var failingBookingIds: Set<UUID> = emptySet()

    private val afterNotes = AtomicReference<(() -> Unit)?>(null)

    /** 다음 글자 칸 수정 포트 호출이 reservation에서 끝난 직후(iam이 응답을 만들기 전) 한 번 부른다 */
    fun afterNextNotesUpdate(action: () -> Unit) = afterNotes.set(action)

    fun reset() {
        failingBookingIds = emptySet()
        afterNotes.set(null)
    }

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is PartnerBookingAdminPort) {
            Proxy.newProxyInstance(
                PartnerBookingAdminPort::class.java.classLoader,
                arrayOf(PartnerBookingAdminPort::class.java),
                HookedPort(bean, this),
            )
        } else {
            bean
        }

    private class HookedPort(
        private val delegate: PartnerBookingAdminPort,
        private val hook: PartnerBookingAdminPortHook,
    ) : InvocationHandler {

        override fun invoke(
            proxy: Any,
            method: Method,
            args: Array<out Any?>?,
        ): Any? {
            val arguments = args ?: emptyArray()
            val failing = hook.failingBookingIds

            if (method.name in PER_BOOKING && arguments.any { it in failing }) throw InjectedDatabaseFailure()

            val result = try {
                method.invoke(delegate, *arguments)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }

            if (method.name.contains(NOTES)) hook.afterNotes.getAndSet(null)?.invoke()

            return result
        }
    }

    private companion object {

        val PER_BOOKING = setOf("approve", "reject", "cancelApproval", "revertConfirm", "changeHold")

        const val NOTES = "Notes"
    }
}
