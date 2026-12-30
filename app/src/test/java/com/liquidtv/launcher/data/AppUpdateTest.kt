package com.liquidtv.launcher.data

import com.liquidtv.launcher.data.AppUpdate.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val page = "https://github.com/mukeshmisshra/Liquid-TV/releases"
    private val mine = Build("com.liquidtv.launcher", 15, listOf("owner"))

    @Test fun onlyTheOwnersNewerBuildMayBeInstalled() {
        assertTrue(AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 16, listOf("owner"))))
        assertFalse("somebody else's key", AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 16, listOf("stranger"))))
        assertFalse("a second key added", AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 16, listOf("owner", "stranger"))))
        assertFalse("no key at all", AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 16, emptyList())))
        assertFalse("another app", AppUpdate.mayReplace(mine, Build("com.example.other", 16, listOf("owner"))))
        assertFalse("the same version", AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 15, listOf("owner"))))
        assertFalse("an older version", AppUpdate.mayReplace(mine, Build("com.liquidtv.launcher", 14, listOf("owner"))))
    }

    @Test fun nothingIsProvenWhenTheOwnKeyCannotBeRead() {
        val unread = Build("com.liquidtv.launcher", 15, emptyList())
        assertFalse(AppUpdate.mayReplace(unread, Build("com.liquidtv.launcher", 16, emptyList())))
    }

    @Test fun readsTheVersionOnlyFromTheOwnersPage() {
        assertEquals("1.7.7", AppUpdate.versionIn("$page/tag/v1.7.7"))
        assertNull(AppUpdate.versionIn(null))
        assertNull("no release yet", AppUpdate.versionIn(page))
        assertNull(AppUpdate.versionIn("$page/tag/beta"))
        assertNull(AppUpdate.versionIn("$page/tag/v1.7.7/../../evil"))
        assertNull("another project", AppUpdate.versionIn("https://github.com/stranger/Liquid-TV/releases/tag/v9.9"))
        assertNull("a hotel's login page", AppUpdate.versionIn("https://hotel-wifi.example/releases/tag/v9.9"))
    }

    @Test fun comparesVersionsByNumber() {
        assertTrue(AppUpdate.newer("1.7.7", "1.7.6"))
        assertTrue("1.7.10 comes after 1.7.9", AppUpdate.newer("1.7.10", "1.7.9"))
        assertTrue(AppUpdate.newer("1.8", "1.7.6"))
        assertFalse(AppUpdate.newer("1.7.6", "1.7.6"))
        assertFalse(AppUpdate.newer("1.7", "1.7.0"))
        assertFalse(AppUpdate.newer("1.6.9", "1.7.6"))
    }
}
