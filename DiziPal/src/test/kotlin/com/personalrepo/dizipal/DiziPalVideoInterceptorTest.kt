package com.personalrepo.dizipal

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class DiziPalVideoInterceptorTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder()
        .addInterceptor(DiziPalVideoInterceptor(sleepMs = {}))
        .build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun retriesTemporaryRateLimitAndReturnsSegment() {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("segment"))

        client.newCall(Request.Builder().url(server.url("/segment.ts")).build()).execute().use {
            assertEquals(200, it.code)
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun doesNotRetryLongServerCooldown() {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "300"))

        client.newCall(Request.Builder().url(server.url("/segment.ts")).build()).execute().use {
            assertEquals(429, it.code)
        }
        assertEquals(1, server.requestCount)
    }
}
