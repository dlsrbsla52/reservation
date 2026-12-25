package com.media.bus.common.test

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * ## 삭제 요청이 담은 키를 기록하는 가짜 S3
 *
 * 모든 요청에 200으로 답한다. 그래서 HEAD로 확인하면 어떤 객체든 있는 것으로 보인다.
 * path-style 주소로 접속하게 설정한다.
 */
class FakeDeleteS3 : AutoCloseable {

    private val batches = CopyOnWriteArrayList<List<String>>()
    private val arrivals = LinkedBlockingQueue<List<String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOCALHOST), 0), 0).apply {
        createContext("/") { answer(it) }
        start()
    }

    val url = "http://$LOCALHOST:${server.address.port}"

    /** 지금까지 받은 삭제 요청의 키 묶음. 받은 순서다 */
    val deleted: List<List<String>>
        get() = batches.toList()

    /** 다음 삭제 요청의 키를 돌려준다. [millis] 안에 오지 않으면 null이다 */
    fun nextDelete(millis: Long = ARRIVAL_MILLIS): List<String>? = arrivals.poll(millis, TimeUnit.MILLISECONDS)

    /** 받은 기록을 지운다 */
    fun reset() {
        batches.clear()
        arrivals.clear()
    }

    override fun close() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        exchange.use {
            val body = it.requestBody.readAllBytes().decodeToString()

            if (it.requestMethod == "POST") {
                val keys = KEY_ELEMENT.findAll(body).map { key -> key.groupValues[1] }.toList()
                batches.add(keys)
                arrivals.add(keys)
                val response = DELETE_OK.toByteArray()
                it.responseHeaders.add("Content-Type", "application/xml")
                it.sendResponseHeaders(OK, response.size.toLong())
                it.responseBody.write(response)
            } else {
                it.sendResponseHeaders(OK, -1)
            }
        }
    }

    private companion object {

        const val LOCALHOST = "127.0.0.1"
        const val OK = 200
        const val ARRIVAL_MILLIS = 10_000L
        const val DELETE_OK = "<DeleteResult></DeleteResult>"
        val KEY_ELEMENT = Regex("<Key>(.*?)</Key>")
    }
}
