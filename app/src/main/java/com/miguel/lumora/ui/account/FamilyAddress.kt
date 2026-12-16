package com.lagradost.cloudstream3.ui.account

import java.net.URI

internal object FamilyAddress {
    fun base(text: String): String {
        val raw = text.trim()
        require(raw.isNotEmpty())
        val uri = URI(if (raw.contains("://")) raw else "https://$raw")
        require(uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null)
        val root = uri.rawPath.substringBefore("/index.php").substringBefore("/apps/")
            .substringBefore("/remote.php/").substringBefore("/login").trimEnd('/')
        require(!root.contains(".."))
        return "https://" + uri.rawAuthority + root
    }

    // Exclude non-HTTPS endpoints, embedded credentials, query tokens and fragments.
    fun shareable(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && url.length <= 2048
    }.getOrDefault(false)
}
