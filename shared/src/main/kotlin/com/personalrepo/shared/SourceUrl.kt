package com.personalrepo.shared

import java.net.IDN
import java.net.URI

/**
 * Adres doğrulama kuralları. Varsayılan değerler üretim içindir (katı).
 * Testler yerel sunucuya bağlanabilmek için gevşek bir politika kullanır.
 */
data class UrlPolicy(
    val allowHttp: Boolean = false,
    val allowPrivateHosts: Boolean = false,
)

sealed class UrlCheck {
    data class Ok(val url: String) : UrlCheck()
    data class Rejected(val reason: String) : UrlCheck()
}

object SourceUrl {
    private val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val label = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val blockedSuffixes = listOf(
        ".localhost", ".local", ".internal", ".lan", ".home.arpa", ".invalid", ".test", ".onion",
    )

    /** Ham değeri "şema://alanadı[:port][/yol]" biçimine getirir ya da nedenini söyleyerek reddeder. */
    fun normalize(raw: String, policy: UrlPolicy = UrlPolicy()): UrlCheck {
        val text = raw.trim()
        if (text.isEmpty()) return UrlCheck.Rejected("boş adres")
        if (text.length > 2048) return UrlCheck.Rejected("adres çok uzun")

        val uri = try {
            URI(text)
        } catch (e: Exception) {
            return UrlCheck.Rejected("adres ayrıştırılamadı")
        }

        val scheme = uri.scheme?.lowercase() ?: return UrlCheck.Rejected("şema yok (https:// ile başlamalı)")
        if (scheme != "https" && !(scheme == "http" && policy.allowHttp)) {
            return UrlCheck.Rejected("yalnızca https adreslerine izin verilir")
        }
        if (uri.rawUserInfo != null) return UrlCheck.Rejected("kullanıcı bilgisi içeren adres kabul edilmez")
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return UrlCheck.Rejected("adres sorgu (?) ya da parça (#) içeremez")
        }

        val rawHost = uri.host ?: return UrlCheck.Rejected("alan adı bulunamadı")
        val host = try {
            IDN.toASCII(rawHost.lowercase())
        } catch (e: Exception) {
            return UrlCheck.Rejected("alan adı geçersiz")
        }

        if (!policy.allowPrivateHosts) {
            if (host.startsWith("[") || host.contains(':')) return UrlCheck.Rejected("IP adresi kabul edilmez")
            if (ipv4.matches(host) || host.all { it.isDigit() || it == '.' }) {
                return UrlCheck.Rejected("IP adresi kabul edilmez")
            }
            if (host == "localhost" || blockedSuffixes.any { host.endsWith(it) }) {
                return UrlCheck.Rejected("yerel/özel alan adı kabul edilmez")
            }
            if (!host.contains('.')) return UrlCheck.Rejected("alan adı en az bir nokta içermeli")
            if (host.length > 253 || host.split('.').any { !label.matches(it) }) {
                return UrlCheck.Rejected("alan adı geçersiz")
            }
        }

        val port = uri.port
        if (port != -1 && port !in 1..65535) return UrlCheck.Rejected("port geçersiz")

        val path = (uri.rawPath ?: "").trimEnd('/')
        if (path.contains("..") || path.contains('\\')) return UrlCheck.Rejected("yol geçersiz")

        val portPart = if (port == -1) "" else ":$port"
        return UrlCheck.Ok("$scheme://$host$portPart$path")
    }

    fun hostOf(url: String): String? = try {
        URI(url).host?.lowercase()?.removePrefix("www.")
    } catch (e: Exception) {
        null
    }
}
