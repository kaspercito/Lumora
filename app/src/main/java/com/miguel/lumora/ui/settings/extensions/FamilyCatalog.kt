package com.lagradost.cloudstream3.ui.settings.extensions

import android.app.Activity
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.lagradost.cloudstream3.PROVIDER_STATUS_DOWN
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.RepositoryManager
import com.lagradost.cloudstream3.ui.account.FamilyAddress
import com.lagradost.cloudstream3.ui.account.FamilyDav
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal object FamilyCatalog {
    private const val alias = "family.catalog.signer.v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(value: String) = Base64.decode(value, Base64.NO_WRAP)
    private fun fingerprint(key: String) = MessageDigest.getInstance("SHA-256")
        .digest(decode(key)).take(8).joinToString("") { "%02X".format(it) }

    data class Entry(val name: String, val url: String, val plugins: Map<String, String>)
    data class Catalog(val entries: List<Entry>, val key: String, val tag: String?, val owner: Boolean) {
        val code get() = fingerprint(key)
        val count get() = entries.sumOf { it.plugins.size }
        val summary get() = "${entries.size} repositorios · $count extensiones\n" +
            entries.joinToString("\n") { "${it.name} (${it.plugins.size})\n${it.url}" }
    }
    private fun trust(ctx: Context) = ctx.getSharedPreferences("family-links", Context.MODE_PRIVATE)
    private const val trusted = "catalog-signer"
    private val hashPattern = Regex("sha256-[a-f0-9]{64}")

    fun read(ctx: Context): Catalog? {
        val result = FamilyDav.exchange(ctx, catalog = true)
        if (result.code == 404) return null
        check(result.code == 200)
        val doc = JSONObject(result.body)
        val key = doc.getString("key")
        val payload = doc.getString("payload")
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(key))))
        verifier.update(payload.toByteArray())
        require(verifier.verify(decode(doc.getString("signature"))))
        val known = trust(ctx).getString(trusted, null)
        if (known != null && known != key) throw SecurityException("Administrador distinto")
        val repos = JSONArray(payload)
        require(repos.length() in 1..100)
        val entries = List(repos.length()) { i ->
            val repo = repos.getJSONObject(i)
            val url = repo.getString("url")
            require(FamilyAddress.shareable(url))
            val plugins = repo.getJSONObject("plugins")
            val hashes = plugins.keys().asSequence().associateWith { name ->
                require(name.isNotBlank() && name.length <= 300)
                plugins.getString(name).also { require(hashPattern.matches(it)) }
            }
            Entry(repo.getString("name").take(100), url, hashes)
        }
        val owner = store().getCertificate(alias)?.publicKey?.encoded?.contentEquals(decode(key)) == true
        return Catalog(entries, key, result.etag, owner)
    }

    fun local(ctx: Context): List<Entry> {
        val installed = PluginManager.getPluginsOnline().associateBy { it.filePath }
        return RepositoryManager.getRepositories().filter { FamilyAddress.shareable(it.url) }.map { repo ->
            val hashes = mutableMapOf<String, String>()
            for (plugin in installed.values) {
                val file = PluginManager.getPluginPath(ctx, plugin.internalName, repo.url)
                if (file.absolutePath == plugin.filePath && file.isFile && plugin.internalName.length in 1..300) {
                    hashes[plugin.internalName] = RepositoryManager.sha256(file)
                }
            }
            Entry(repo.name.take(100), repo.url, hashes)
        }
    }

    fun publish(ctx: Context, entries: List<Entry>, previous: Catalog?): String {
        require(entries.size in 1..100 && previous?.owner != false)
        val keys = store()
        if (!keys.containsAlias(alias)) {
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
                generateKeyPair()
            }
        }
        val key = encode(keys.getCertificate(alias).publicKey.encoded)
        val payload = JSONArray().apply {
            entries.forEach { put(JSONObject().put("name", it.name).put("url", it.url)
                .put("plugins", JSONObject(it.plugins))) }
        }.toString()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.getKey(alias, null) as java.security.PrivateKey)
        signer.update(payload.toByteArray())
        val body = JSONObject().put("key", key).put("payload", payload)
            .put("signature", encode(signer.sign())).toString()
        val condition = if (previous == null) "*" else requireNotNull(previous.tag)
        check(FamilyDav.exchange(ctx, body, condition, catalog = true).code in 200..299)
        trust(ctx).edit().putString(trusted, key).apply()
        return fingerprint(key)
    }

    suspend fun install(activity: Activity, catalog: Catalog): String {
        check(!PluginManager.isSafeMode())
        trust(activity).edit().putString(trusted, catalog.key).apply()
        val existing = RepositoryManager.getRepositories().map { it.url }.toMutableSet()
        val installed = PluginManager.getPluginsOnline().map { it.internalName }.toMutableSet()
        var added = 0
        var downloaded = 0
        var kept = 0
        var failedRepos = 0
        for (entry in catalog.entries) {
            currentCoroutineContext().ensureActive()
            try {
                val repo = RepositoryData(entry.name, entry.url)
                val available = RepositoryManager.getRepoPlugins(repo)
                if (available == null) { failedRepos++; continue }
                if (entry.url !in existing) {
                    RepositoryManager.addRepository(repo)
                    existing.add(entry.url)
                    added++
                }
                val listed = available.associateBy { it.plugin.internalName }
                for ((name, hash) in entry.plugins) {
                    currentCoroutineContext().ensureActive()
                    val path = PluginManager.getPluginPath(activity, name, entry.url)
                    if (name in installed || path.exists()) { kept++; continue }
                    val plugin = listed[name]?.plugin ?: continue
                    if (plugin.status == PROVIDER_STATUS_DOWN || !plugin.url.startsWith("https://")) continue
                    if (plugin.fileHash != null && plugin.fileHash != hash) continue
                    // Validate against the administrator's installed bytes, never run code from the cloud document.
                    if (PluginManager.downloadPlugin(activity, plugin.url, hash, name, entry.url, false)) {
                        installed.add(name)
                        downloaded++
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failedRepos++ }
        }
        val pending = catalog.count - downloaded - kept
        return "Repositorios añadidos · $added\nExtensiones descargadas · $downloaded\nYa presentes · $kept\n" +
            "Repositorios con errores · $failedRepos\nExtensiones pendientes · $pending\n\n" +
            (if (pending > 0) "Si cambió la versión de una extensión, actualízala en el administrador y vuelve a compartir.\n\n" else "") +
            "Vuelve a abrir la app para cargar las extensiones nuevas."
    }
}
