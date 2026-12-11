package com.personalrepo.shared

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper

/** sources.json yapısal olarak kullanılamaz durumdaysa fırlatılır; çağıran önceki geçerli yapılandırmayı korur. */
class ConfigException(message: String) : Exception(message)

/**
 * @param accepted anahtar -> doğrulanmış ve normalleştirilmiş temel adres
 * @param rejected anahtar -> reddedilme nedeni (tek bir bozuk satır diğerlerini etkilemez)
 */
class ParsedSources(val accepted: Map<String, String>, val rejected: Map<String, String>)

object SourcesParser {
    const val MAX_BYTES = 64 * 1024
    private val keyPattern = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val mapper = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    /**
     * Biçim: {"kaynak_anahtari": "https://alanadi.tld", ...}
     * "_" ile başlayan anahtarlar açıklama sayılır ve yok sayılır.
     */
    fun parse(json: String, policy: UrlPolicy = UrlPolicy()): ParsedSources {
        if (json.length > MAX_BYTES) throw ConfigException("sources.json çok büyük")

        val root = try {
            mapper.readTree(json)
        } catch (e: Exception) {
            throw ConfigException("sources.json geçerli bir JSON değil")
        }
        if (root == null || !root.isObject) throw ConfigException("sources.json bir JSON nesnesi olmalı")

        val accepted = LinkedHashMap<String, String>()
        val rejected = LinkedHashMap<String, String>()

        for ((key, node) in root.fields().asSequence().map { it.key to it.value }) {
            if (key.startsWith("_")) continue
            if (!keyPattern.matches(key)) {
                rejected[key] = "anahtar adı geçersiz"
                continue
            }
            if (!node.isTextual) {
                rejected[key] = "değer metin (string) olmalı"
                continue
            }
            when (val check = SourceUrl.normalize(node.asText(), policy)) {
                is UrlCheck.Ok -> accepted[key] = check.url
                is UrlCheck.Rejected -> rejected[key] = check.reason
            }
        }

        // Dosya yanlışlıkla boşaltılırsa ya da tüm satırlar bozulursa eski yapılandırma korunur.
        if (accepted.isEmpty()) {
            throw ConfigException(
                if (rejected.isEmpty()) "sources.json boş" else "sources.json içinde geçerli adres yok"
            )
        }
        return ParsedSources(accepted, rejected)
    }
}
