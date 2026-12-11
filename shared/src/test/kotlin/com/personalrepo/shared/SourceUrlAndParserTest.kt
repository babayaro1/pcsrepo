package com.personalrepo.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SourceUrlAndParserTest {

    private fun ok(raw: String, policy: UrlPolicy = UrlPolicy()): String =
        (SourceUrl.normalize(raw, policy) as? UrlCheck.Ok)?.url ?: fail("kabul edilmeliydi: $raw").let { "" }

    private fun rejected(raw: String, policy: UrlPolicy = UrlPolicy()) {
        val r = SourceUrl.normalize(raw, policy)
        assertTrue("reddedilmeliydi: $raw -> $r", r is UrlCheck.Rejected)
    }

    @Test
    fun normalizesCaseAndTrailingSlash() {
        assertEquals("https://example.com", ok("  HTTPS://Example.COM/  "))
        assertEquals("https://example.com/mirror", ok("https://example.com/mirror/"))
        assertEquals("https://example.org:8443", ok("https://example.org:8443"))
    }

    @Test
    fun rejectsUnsafeOrMalformedAddresses() {
        rejected("")
        rejected("example.com")                  // şema yok
        rejected("http://example.com")           // https zorunlu
        rejected("ftp://example.com")
        rejected("https://127.0.0.1")            // IP
        rejected("https://192.168.1.10")
        rejected("https://[::1]")
        rejected("https://2130706433")           // sayısal IP
        rejected("https://localhost")
        rejected("https://intranet")             // noktasız
        rejected("https://printer.local")
        rejected("https://user:pass@example.com")
        rejected("https://example.com/?a=1")
        rejected("https://example.com/#x")
        rejected("https://exa mple.com")
        rejected("https://example.com/../x")
    }

    @Test
    fun relaxedPolicyAllowsLocalTestServers() {
        val relaxed = UrlPolicy(allowHttp = true, allowPrivateHosts = true)
        assertEquals("http://127.0.0.1:8080", ok("http://127.0.0.1:8080/", relaxed))
    }

    @Test
    fun parserAcceptsFlatMapAndIgnoresUnderscoreKeys() {
        val parsed = SourcesParser.parse(
            """{"_not":"açıklama","source1":"https://example125.com","source2":"https://example.org/","source3":"https://example.net"}"""
        )
        assertEquals(
            mapOf(
                "source1" to "https://example125.com",
                "source2" to "https://example.org",
                "source3" to "https://example.net",
            ),
            parsed.accepted,
        )
        assertTrue(parsed.rejected.isEmpty())
    }

    @Test
    fun oneBadLineDoesNotBreakTheOthers() {
        val parsed = SourcesParser.parse(
            """{"good":"https://example.com","badscheme":"http://example.com","badtype":42,"bad key":"https://example.net"}"""
        )
        assertEquals(setOf("good"), parsed.accepted.keys)
        assertEquals(setOf("badscheme", "badtype", "bad key"), parsed.rejected.keys)
    }

    @Test
    fun structurallyBrokenConfigsAreRefused() {
        val broken = listOf(
            "",
            "{not json",
            "[]",
            "\"text\"",
            "{}",                                           // yanlışlıkla boşaltılmış dosya
            """{"a":"http://nope.example"}""",              // hiç geçerli adres yok
            """{"a":"https://example.com"} trailing""",
            "{\"a\":\"https://example.com\",\"pad\":\"" + "x".repeat(SourcesParser.MAX_BYTES) + "\"}",
        )
        for (json in broken) {
            try {
                SourcesParser.parse(json)
                fail("ConfigException beklenirdi: ${json.take(40)}")
            } catch (e: ConfigException) {
                // beklenen
            }
        }
    }
}
