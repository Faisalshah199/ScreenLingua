package com.screenlingua.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parsesStandardAndPrefixedSemanticVersions() {
        assertEquals(SemanticVersion.ParsedVersion(3, 1, 0), SemanticVersion.parse("v3.1.0"))
        assertEquals(SemanticVersion.ParsedVersion(3, 1, 0), SemanticVersion.parse("3.1.0"))
        assertEquals(SemanticVersion.ParsedVersion(2, 4, 0), SemanticVersion.parse("V2.4"))
        assertEquals(SemanticVersion.ParsedVersion(4, 0, 12), SemanticVersion.parse("release-4.0.12"))
        assertNull(SemanticVersion.parse("invalid"))
        assertNull(SemanticVersion.parse(""))
    }

    @Test
    fun comparesRemoteAndCurrentVersionsAccurately() {
        assertTrue(SemanticVersion.isRemoteNewer("v3.2.0", "3.1.0"))
        assertTrue(SemanticVersion.isRemoteNewer("v3.1.1", "3.1.0"))
        assertTrue(SemanticVersion.isRemoteNewer("4.0.0", "3.9.9"))

        assertFalse(SemanticVersion.isRemoteNewer("v3.1.0", "3.1.0"))
        assertFalse(SemanticVersion.isRemoteNewer("v3.0.9", "3.1.0"))
        assertFalse(SemanticVersion.isRemoteNewer("v2.9.9", "3.1.0"))
        assertFalse(SemanticVersion.isRemoteNewer(null, "3.1.0"))
    }

    @Test
    fun extractsSha256FromGitHubDigestOrReleaseNotes() {
        val sampleHash = "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0"
        assertEquals(sampleHash, SemanticVersion.extractSha256("sha256:$sampleHash", null))
        assertEquals(
            sampleHash,
            SemanticVersion.extractSha256(null, "Bug fixes.\n\nSHA-256: `${sampleHash.uppercase()}`")
        )
        assertNull(SemanticVersion.extractSha256("sha256:tooshort", "No hash here"))
    }

    @Test
    fun calculatesDownloadProgressPercentageSafely() {
        assertEquals(0, DownloadProgress(0L, 0L).percent)
        assertEquals(50, DownloadProgress(500L, 1000L).percent)
        assertEquals(100, DownloadProgress(1200L, 1000L).percent)
    }
}
