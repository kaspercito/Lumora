package com.lagradost.cloudstream3.ui.account

import org.junit.Assert.*
import org.junit.Test

class FamilyTest {
    @Test fun serverAddresses() {
        val base = "https://example.org"
        assertEquals(base, FamilyAddress.base("example.org"))
        assertEquals(base, FamilyAddress.base("$base/apps/subscriptionmanager/"))
        assertEquals(base, FamilyAddress.base("$base/apps/files/?dir=/"))
        assertEquals("$base/cloud", FamilyAddress.base("$base/cloud/index.php/apps/files/"))
        assertEquals("$base/cloud", FamilyAddress.base("$base/cloud/remote.php/dav/files/user/"))
        assertTrue(runCatching { FamilyAddress.base("http://example.org") }.isFailure)
        assertTrue(runCatching { FamilyAddress.base("https://user@example.org/") }.isFailure)
    }
    @Test fun repositoryAddresses() {
        assertTrue(FamilyAddress.shareable("https://example.org/builds/repo.json"))
        for (url in listOf("http://example.org/repo.json", "https://user:password@example.org/repo.json",
            "https://example.org/repo.json?key=private", "https://example.org/repo.json#fragment", "invalid")) {
            assertFalse(FamilyAddress.shareable(url))
        }
    }
    @Test fun pinLimits() {
        for (pin in listOf("", "123", "123456789", "111a", " 1234")) assertFalse(ProfilePin.valid(pin))
        for (pin in listOf("0123", "00000000", "12345")) assertTrue(ProfilePin.valid(pin))
    }
    @Test fun pinSecrets() {
        val encoded = ProfilePin.encode("01234567")
        assertTrue(ProfilePin.encoded(encoded))
        assertNotEquals(encoded, ProfilePin.encode("01234567"))
        assertTrue(ProfilePin.verify(encoded, "01234567"))
        assertFalse(ProfilePin.verify(encoded, "01234568"))
        assertTrue(ProfilePin.verify("0123", "0123"))
        assertFalse(ProfilePin.verify("pin1:bad", "1234"))
    }
    @Test fun cooldown() {
        repeat(5) { assertFalse(ProfilePin.verify("0001", "1111")) }
        assertFalse(ProfilePin.verify("0001", "0001"))
        assertTrue(ProfilePin.remaining("0001") > 0)
        assertTrue(ProfilePin.verify("0002", "0002"))
    }
    @Test fun privateData() {
        for (path in listOf("account_token/1", "1/video_pos_dur/1", "search_history/2", "video_pos_dur/3/4",
                            "video_pos_dur/../1", "password/1", "home_api_used")) assertFalse(FamilyMerge.allowed(path))
        assertTrue(FamilyMerge.allowed("family_header/-44"))
    }
    @Test fun preserveIndependentChanges() {
        val pos = "video_pos_dur/2"
        val fav = "result_favorites_state_data/1"
        val base = mapOf(pos to "10")
        assertEquals(mapOf(pos to "20", fav to "added"),
            FamilyMerge.merge(base, mapOf(pos to "20"), base + (fav to "added")))
        assertEquals(emptyMap<String,String>(), FamilyMerge.merge(base, emptyMap(), base))
        assertEquals(emptyMap<String,String>(), FamilyMerge.merge(base, base, emptyMap()))
        assertEquals(mapOf(pos to "30"), FamilyMerge.merge(base, base, mapOf(pos to "30")))
    }
}