package com.voidlysmart

import com.wireguard.crypto.KeyPair
import org.json.JSONObject
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

class IssuedProfile(val region: String, val profile: Profile, val expiry: Long, val name: String? = null)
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
        val full = template.removePrefix("\uFEFF").lineSequence().joinToString("\n") { line ->
            if (line.substringBefore('#').trim() == "[Interface]") "[Interface]\nPrivateKey = $key" else line
        }
        return Profile.batch(full).single().also { require(!it.awg) }
    }

    suspend fun issue(repo: Repository, region: String): Server = repo.issueVoidly(region)

    fun generate(region: String): IssuedProfile {
        val pair = KeyPair()
        val response = JSONObject(post(request(region, pair.publicKey.toBase64())))
        val actual = response.getString("regionId")
        require(actual.matches(regionPattern))
        val profile = assemble(response.getJSONObject("wg").getString("config"), pair.privateKey.toBase64())
        val expiry = Instant.parse(response.getString("expiresAt"))
        require(expiry.isAfter(Instant.now()))
        val wg = response.getJSONObject("wg")
        val name = listOf(wg.optString("name", ""), profile.providerName, wg.optString("filename", ""),
            response.optString("regionName", ""), response.optString("city", ""))
            .firstNotNullOfOrNull(Profile::safeName)
        return IssuedProfile(actual, profile, expiry.toEpochMilli(), name)
    }
}
