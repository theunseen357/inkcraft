package com.inkcraft.onyx

import com.inkcraft.onyx.data.AppUpdateManager
import com.inkcraft.onyx.data.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionComparatorTest {

    @Test
    fun ordersZeroPointNumericVersionsCorrectly() {
        assertTrue(VersionComparator.isNewer("0.2", "0.1"))
        assertTrue(VersionComparator.isNewer("0.4", "0.1"))
        assertTrue(VersionComparator.isNewer("0.11", "0.4"))
        assertTrue(VersionComparator.isNewer("0.103", "0.11"))
        assertTrue(VersionComparator.isNewer("v0.103", "0.102"))
        assertFalse(VersionComparator.isNewer("0.4", "0.11"))
        assertFalse(VersionComparator.isNewer("v0.1", "0.1"))
        assertEquals(0, VersionComparator.compare("v0.11", "0.11"))
    }

    @Test
    fun sanitizesGitHubRepoSlugs() {
        assertEquals("theunseen357/inkcraft", AppUpdateManager.sanitizeRepoSlug("theunseen357/inkcraft"))
        assertEquals(
            "theunseen357/inkcraft",
            AppUpdateManager.sanitizeRepoSlug("https://github.com/theunseen357/inkcraft.git"),
        )
        assertEquals(
            "theunseen357/inkcraft",
            AppUpdateManager.sanitizeRepoSlug("github.com/theunseen357/inkcraft/"),
        )
        assertEquals(null, AppUpdateManager.sanitizeRepoSlug("invalid-only-one-part"))
    }
}
