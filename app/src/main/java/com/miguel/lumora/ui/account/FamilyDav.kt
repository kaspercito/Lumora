package com.lagradost.cloudstream3.ui.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

internal object FamilyDav {
    private const val KEY = "family.nextcloud.v1"
    private const val LIMIT = 6 * 1024 * 1024
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun file(ctx: Context) = ctx.noBackupFilesDir.resolve("family-login")
    fun linked(ctx: Context) = file(ctx).isFile
    fun disconnect(ctx: Context) { check(!linked(ctx) || file(ctx).delete()) }
    private fun session(ctx: Context): JSONObject {
        val bytes = file(ctx).readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
    }
    private fun endpoint(url: String): URL = URL(url).also {
        require(it.protocol == "https" && it.userInfo == null && it.host.isNotBlank())
    }
    private fun sameHost(base: String, url: String): String {
        val a = endpoint(base)
        val b = endpoint(url)
        require(a.host.equals(b.host, true) && a.port == b.port)
        return url
    }
    data class Answer(val code: Int, val body: String, val etag: String?)
    private fun call(url: String, method: String, data: String? = null,
                     auth: String? = null, condition: String? = null): Answer {
        val conn = endpoint(url).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.useCaches = false
            conn.requestMethod = method
            conn.setRequestProperty("User-Agent", "LaMejorFamilia Android")
            if (auth != null) conn.setRequestProperty("Authorization", auth)
            if (condition != null) conn.setRequestProperty(if (condition == "*") "If-None-Match" else "If-Match", condition)
            if (data != null) {
                val bytes = data.toByteArray()
                require(bytes.size <= LIMIT)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", if (method == "PUT") "application/json" else "application/x-www-form-urlencoded")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            if (code == 404 || code == 412) return Answer(code, "", null)
            check(code in 200..299) { "HTTP $code" }
            val body = conn.inputStream.bufferedReader().use { reader ->
                val buf = CharArray(4096)
                val content = StringBuilder()
                while (true) {
                    val count = reader.read(buf)
                    if (count == -1) break
                    require(content.length + count <= LIMIT)
                    content.append(buf, 0, count)
                }
                content.toString()
            }
            return Answer(code, body, conn.getHeaderField("ETag"))
        } finally { conn.disconnect() }
    }
    data class Login(val base: String, val browser: String, val poll: String, val token: String)
    fun start(server: String): Login {
        val base = FamilyAddress.base(server)
        val json = JSONObject(call("$base/index.php/login/v2", "POST", "").body)
        val poll = json.getJSONObject("poll")
        return Login(base, sameHost(base, json.getString("login")),
            sameHost(base, poll.getString("endpoint")), poll.getString("token"))
    }
    fun poll(login: Login): JSONObject? {
        val result = call(login.poll, "POST", "token=" + URLEncoder.encode(login.token, "UTF-8"))
        if (result.code == 404) return null
        return JSONObject(result.body).also {
            sameHost(login.base, it.getString("server"))
            require(it.getString("loginName").isNotBlank() && it.getString("appPassword").isNotBlank())
        }
    }
    fun save(ctx: Context, account: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        require(cipher.iv.size == 12)
        file(ctx).writeBytes(cipher.iv + cipher.doFinal(account.toString().toByteArray()))
    }
    fun exchange(ctx: Context, body: String? = null, condition: String? = null, catalog: Boolean = false): Answer {
        val account = session(ctx)
        val filename = if (catalog) "LaMejorFamilia-repos-v1.json" else "LaMejorFamilia-v1.json"
        val url = account.getString("server").trimEnd('/') + "/remote.php/webdav/$filename"
        val secret = account.getString("loginName") + ":" + account.getString("appPassword")
        val auth = "Basic " + Base64.encodeToString(secret.toByteArray(), Base64.NO_WRAP)
        return call(url, if (body == null) "GET" else "PUT", body, auth, condition)
    }
}
