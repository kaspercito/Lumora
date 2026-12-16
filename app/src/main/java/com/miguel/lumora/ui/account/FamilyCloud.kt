package com.lagradost.cloudstream3.ui.account

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

internal object FamilyCloud {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("family-links", Context.MODE_PRIVATE)
    fun link(ctx: Context, index: Int) = prefs(ctx).getString("id-$index", null)
    fun nextIndex(keys: Set<Int>): Int {
        val prefs = CloudStreamApp.context?.let { prefs(it) }
        val next = maxOf(keys.maxOrNull() ?: 0, prefs?.getInt("last-index", 0) ?: 0) + 1
        prefs?.edit()?.putInt("last-index", next)?.apply()
        return next
    }
    fun unlink(index: Int) {
        val ctx = CloudStreamApp.context ?: return
        prefs(ctx).edit().remove("id-$index").remove("base-$index").apply()
    }
    suspend fun disconnect(ctx: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            FamilyDav.disconnect(ctx)
            val store = prefs(ctx)
            store.edit().clear().putInt("last-index", store.getInt("last-index", 0)).apply()
        }
    }
    private fun snapshot(ctx: Context, index: Int): Map<String, String> {
        val prefix = "$index/"
        val all = ctx.getSharedPrefs().all
        val values = all.mapNotNull { (key, value) ->
            if (value !is String || !key.startsWith(prefix)) return@mapNotNull null
            val path = key.removePrefix(prefix)
            if (FamilyMerge.allowed(path)) path to value else null
        }.toMap().toMutableMap()
        for (path in values.keys.toList()) {
            if (!path.startsWith("result_resume_watching_2/")) continue
            val id = path.substringAfter('/')
            val header = all["download_header_cache/$id"] as? String ?: continue
            values["family_header/$id"] = header
        }
        return values.filterKeys { !it.startsWith("family_header/") || "result_resume_watching_2/${it.substringAfter('/')}" in values }
    }
    private fun JSONObject.valuesMap() = keys().asSequence().filter(FamilyMerge::allowed)
        .associateWith { getString(it) }

    private fun applyChanges(ctx: Context, index: Int, id: String, before: Map<String, String>,
                             merged: Map<String, String>): Boolean {
        if (link(ctx, index) != id) return false
        val store = ctx.getSharedPrefs()
        val edit = store.edit()
        var changed = false
        for (path in before.keys + merged.keys) {
            val key = "$index/$path"
            if (before[path] == merged[path] || store.getString(key, null) != before[path]) continue
            changed = true
            val value = merged[path]
            if (value == null) edit.remove(key) else edit.putString(key, value)
        }
        if (changed) edit.apply()
        prefs(ctx).edit().putString("base-$index", JSONObject(merged).toString()).apply()
        return changed
    }

    data class Remote(val id: String, val name: String, val avatar: Int, val pin: String?)
    private fun readFile(ctx: Context): Pair<JSONObject, String> {
        val response = FamilyDav.exchange(ctx)
        if (response.code == 404) return JSONObject() to "*"
        check(response.code == 200)
        return JSONObject(response.body) to requireNotNull(response.etag)
    }
    suspend fun list(ctx: Context): List<Remote> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val doc = readFile(ctx).first
            doc.keys().asSequence().map { id ->
                require(UUID.fromString(id).toString() == id)
                val item = doc.getJSONObject(id)
                val pin = item.optString("pin", "").ifEmpty { null }
                require(pin == null || ProfilePin.encoded(pin))
                Remote(id, item.getString("name").take(100), item.getInt("avatar").coerceAtLeast(0), pin)
            }.toList()
        }
    }

    // A remote profile always gets a fresh local slot, never a match by name or array position.
    suspend fun importProfile(ctx: Context, remote: Remote, keys: Set<Int>): Account = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(keys.none { link(ctx, it) == remote.id })
            val doc = readFile(ctx).first.getJSONObject(remote.id)
            require(doc.optString("pin", "").ifEmpty { null } == remote.pin)
            val values = doc.getJSONObject("data").valuesMap()
            val index = nextIndex(keys)
            prefs(ctx).edit().putString("id-$index", remote.id).apply()
            applyChanges(ctx, index, remote.id, emptyMap(), values)
            Account(index, remote.name, defaultImageIndex = remote.avatar, lockPin = remote.pin)
        }
    }
    suspend fun publish(ctx: Context, account: Account) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(link(ctx, account.keyIndex) == null)
            val (doc, tag) = readFile(ctx)
            val id = UUID.randomUUID().toString()
            val values = snapshot(ctx, account.keyIndex)
            val pin = account.lockPin?.let { if (ProfilePin.encoded(it)) it else ProfilePin.encode(it) }
            doc.put(id, JSONObject().put("name", account.name).put("avatar", account.defaultImageIndex)
                .put("pin", pin ?: "").put("data", JSONObject(values)))
            check(FamilyDav.exchange(ctx, doc.toString(), tag).code in 200..299)
            prefs(ctx).edit().putString("id-${account.keyIndex}", id)
                .putString("base-${account.keyIndex}", JSONObject(values).toString()).apply()
        }
    }

    suspend fun sync(ctx: Context, index: Int): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = link(ctx, index) ?: return@withLock false
            val base = JSONObject(prefs(ctx).getString("base-$index", null) ?: "{}").valuesMap()
            repeat(3) {
                val (doc, tag) = readFile(ctx)
                val profile = doc.getJSONObject(id)
                val remote = profile.getJSONObject("data").valuesMap()
                val local = snapshot(ctx, index)
                val merged = FamilyMerge.merge(base, local, remote)
                if (merged != remote) {
                    profile.put("data", JSONObject(merged))
                    val response = FamilyDav.exchange(ctx, doc.toString(), tag)
                    if (response.code == 412) return@repeat
                    check(response.code in 200..299)
                }
                if (merged == local && base == merged) return@withLock false
                return@withLock applyChanges(ctx, index, id, local, merged)
            }
            error("Conflicto temporal")
        }
    }
    fun observe(activity: MainActivity) {
        val ctx = activity.applicationContext
        val index = DataStoreHelper.selectedKeyIndex
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            var job: Job? = null
            override fun onStart(owner: LifecycleOwner) {
                if (link(ctx, index) == null || !FamilyDav.linked(ctx)) return
                job = owner.lifecycleScope.launch {
                    while (isActive && index == DataStoreHelper.selectedKeyIndex) {
                        val changed = try { sync(ctx, index) } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) { false }
                        if (changed && index == DataStoreHelper.selectedKeyIndex) {
                            MainActivity.bookmarksUpdatedEvent(true)
                            MainActivity.reloadLibraryEvent(true)
                            MainActivity.reloadHomeEvent(true)
                        }
                        delay(60_000)
                    }
                }
            }
            override fun onStop(owner: LifecycleOwner) {
                if (job == null) return
                job?.cancel()
                job = null
                scope.launch { runCatching { sync(ctx, index) } }
            }
        })
    }
}
