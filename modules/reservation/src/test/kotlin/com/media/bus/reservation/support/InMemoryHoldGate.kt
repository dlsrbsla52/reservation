package com.media.bus.reservation.support

import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.slot.SlotRef
import com.media.bus.reservation.slot.StopSlot
import io.mockk.every
import io.mockk.mockk
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Redis를 메모리로 흉내 낸 게이트. 키 하나는 한 명만 얻고, 확정하면 누가 지울 때까지 남는다 */
class InMemoryHoldGate {

    /** NORMAL은 정상, BLOCKED는 늘 못 잡음, DOWN은 Redis 장애다 */
    enum class Mode { NORMAL, BLOCKED, DOWN }

    private val holders = ConcurrentHashMap<String, String>()
    private val acquired = ConcurrentHashMap<String, AtomicInteger>()
    private val blocksLeft = AtomicInteger()

    @Volatile
    var mode: Mode = Mode.NORMAL

    val gate: StopHoldGate = mockk<StopHoldGate>().also { mock ->
        every { mock.tryEnter(any(), any()) } answers { enter(StopHoldGate.keyOf(firstArg(), secondArg())) }
        every { mock.confirm(any()) } returns Unit
        every { mock.leave(any()) } answers { release(firstArg()) }
        every { mock.evict(any()) } answers { clear(firstArg<SlotRef>().stopId) }
        every { mock.holding<Any>(any(), any()) } answers { callOriginal() }
    }

    private fun enter(key: String): StopHoldGate.Pass? {
        if (mode == Mode.DOWN) return StopHoldGate.Pass(key, null)
        if (mode == Mode.BLOCKED || blocksLeft.getAndUpdate { maxOf(it - 1, 0) } > 0) return null

        val token = UUID.randomUUID().toString()
        if (holders.putIfAbsent(key, token) != null) return null

        acquired.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()

        return StopHoldGate.Pass(key, token)
    }

    private fun release(pass: StopHoldGate.Pass) {
        pass.token?.let { holders.remove(pass.key, it) }
    }

    /** 다음 [times]번의 시도만 못 잡게 한다 */
    fun blockNext(times: Int) = blocksLeft.set(times)

    /** 점유가 시간이 지나 사라진 것처럼 지운다 */
    fun clear(stopId: UUID) {
        holders.remove(StopHoldGate.keyOf(stopId, StopSlot.DEFAULT_NO))
    }

    fun isHeld(stopId: UUID): Boolean = holders.containsKey(StopHoldGate.keyOf(stopId, StopSlot.DEFAULT_NO))

    /** 정류장의 잠금을 얻은 횟수. 1이면 한 번 얻은 뒤 놓았다 다시 잡지 않았다는 뜻이다 */
    fun acquiredCount(stopId: UUID): Int = acquired[StopHoldGate.keyOf(stopId, StopSlot.DEFAULT_NO)]?.get() ?: 0
}
