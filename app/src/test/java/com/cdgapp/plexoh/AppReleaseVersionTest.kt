package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.update.AppReleaseVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppReleaseVersionTest {

    @Test
    fun comparesSemanticVersionsAndAcceptsTagPrefix() {
        assertEquals(1, AppReleaseVersion.compare("v1.2.0", "1.1.9"))
        assertEquals(0, AppReleaseVersion.compare("v2.0.0", "2.0.0"))
        assertEquals(-1, AppReleaseVersion.compare("1.9.9", "2.0.0"))
    }

    @Test
    fun rejectsVersionsOutsideSupportedFormat() {
        assertNull(AppReleaseVersion.compare("latest", "1.0.0"))
        assertNull(AppReleaseVersion.compare("1.0.1", "1.0"))
    }
}
