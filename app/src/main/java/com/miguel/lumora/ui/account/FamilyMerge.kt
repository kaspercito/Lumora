package com.lagradost.cloudstream3.ui.account

internal object FamilyMerge {
    private val folders = setOf("family_header", "video_pos_dur", "video_watch_state", "result_watch_state",
        "result_watch_state_data", "result_favorites_state_data", "result_resume_watching_2",
        "result_episode", "result_season", "result_dub")
    fun allowed(path: String) = path.substringBefore('/') in folders &&
        path.substringAfter('/', "").toIntOrNull() != null
    // Only publish keys that changed locally since the last successful exchange.
    // Keep remote edits and removals on untouched keys. Local edits win ties.
    fun merge(base: Map<String, String>, local: Map<String, String>, remote: Map<String, String>): Map<String, String> {
        val out = remote.filterKeys(::allowed).toMutableMap()
        for (key in base.keys + local.keys) {
            if (!allowed(key) || base[key] == local[key]) continue
            val newValue = local[key]
            if (newValue == null) out.remove(key) else out[key] = newValue
        }
        return out
    }
}
