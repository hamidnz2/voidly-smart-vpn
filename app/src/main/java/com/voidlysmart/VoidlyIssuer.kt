package com.voidlysmart

import com.wireguard.crypto.KeyPair
import org.json.JSONObject
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

// The website generator's format can change. One explicit request, no redirect or retry.
class IssuanceError(val status: Int) : Exception()

object VoidlyIssuer {
    private val regionPattern = Regex("[A-Za-z0-9_-]{1,48}")

    internal fun request(region: String, publicKey: String): ByteArray {
        require(region.matches(regionPattern))
        return JSONObject().put("regionId", region).put("destination", "general")
            .put("privacyLevel", 2).put("clientPubKey", publicKey).toString().toByteArray()
    }

    private fun post(payload: ByteArray): String {
        val conn = URL("https://api.voidly.ai/session").openConnection() as HttpsURLConnection
        return try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 12000
            conn.readTimeout = 20000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(payload.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            if (status !in 200..299) throw IssuanceError(status)
            conn.inputStream.bounded().decodeToString(throwOnInvalidSequence = true)
        } finally { conn.disconnect() }
    }

    internal fun assemble(template: String, key: String): Profile {
        val clean = template.removePrefix("\uFEFF").lineSequence()
            .map { it.substringBefore('#').trim() }.filter { it.isNotBlank() }.joinToString("\n")
        require(clean.startsWith("[Interface]"))
        require(clean.lineSequence().none { it.substringBefore('=').trim().equals("PrivateKey", true) })
        val full = clean.replaceFirst("[Interface]", "[Interface]\nPrivateKey = $key")
        return Profile.batch(full).single().also { require(!it.awg) }
    }

    suspend fun issue(repo: Repository, region: String): Server {
        val pair = KeyPair()
        val response = JSONObject(post(request(region, pair.publicKey.toBase64())))
        val actual = response.getString("regionId")
        require(actual.matches(regionPattern))
        val profile = assemble(response.getJSONObject("wg").getString("config"), pair.privateKey.toBase64())
        val expiry = response.optString("expiresAt").let { value ->
            runCatching { Instant.parse(value) }.getOrNull()
        }
        if (expiry != null) require(expiry.isAfter(Instant.now()))
        val label = "Voidly " + actual.take(16) + (expiry?.let { " " + it.toString().take(10) } ?: "")
        return repo.add(profile.render(), label).single()
    }
}
