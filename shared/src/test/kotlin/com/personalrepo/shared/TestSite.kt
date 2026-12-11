package com.personalrepo.shared

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Gerçek HTTP davranışını (durum kodu, gecikme, yönlendirme) test etmek için yerel sahte site.
 * Android birim test sınıf yolunda com.sun.net.httpserver görünmediği için düz ServerSocket kullanır.
 */
class TestSite : AutoCloseable {
    class Route(
        val status: Int = 200,
        val body: String = "",
        val delayMs: Long = 0,
        val location: String? = null,
    )

    private val routes = ConcurrentHashMap<String, Route>()
    private val hitCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    val base: String get() = "http://127.0.0.1:${server.localPort}"

    init {
        pool.execute {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: Exception) {
                    break
                }
                pool.execute { handle(socket) }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use {
            try {
                val reader = BufferedReader(InputStreamReader(it.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                while (true) { // başlıkları tüket
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }
                val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                hitCounts.getOrPut(path) { AtomicInteger() }.incrementAndGet()

                val route = routes[path] ?: Route(404, "yok")
                if (route.delayMs > 0) Thread.sleep(route.delayMs)

                val bytes = route.body.toByteArray(Charsets.UTF_8)
                val head = StringBuilder("HTTP/1.1 ${route.status} X\r\n")
                if (route.location != null) head.append("Location: ${route.location}\r\n")
                head.append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                val out = it.getOutputStream()
                out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                out.write(bytes)
                out.flush()
            } catch (e: Exception) {
                // istemci zaman aşımıyla bağlantıyı kapatmış olabilir
            }
        }
    }

    fun route(path: String, status: Int = 200, body: String = "", delayMs: Long = 0, location: String? = null) {
        routes[path] = Route(status, body, delayMs, location)
    }

    fun hits(path: String): Int = hitCounts[path]?.get() ?: 0

    override fun close() {
        server.close()
        pool.shutdownNow()
    }
}
