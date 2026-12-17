package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFallbackTest {
    @Test
    fun anOlderPageWithoutTheButtonGetsTheAppsOwn() {
        // A server older than the page's ⚙: the only way into Settings.
        assertTrue(SettingsFallback.show(pageLoaded = true, pageHasButton = false))
    }

    @Test
    fun aPageThatShowsItsButtonGetsNothingOverIt() {
        assertFalse(SettingsFallback.show(pageLoaded = true, pageHasButton = true))
    }

    @Test
    fun nothingWhileThePageIsNotShowing() {
        // Still loading, or the status screen with its own Settings button.
        assertFalse(SettingsFallback.show(pageLoaded = false, pageHasButton = false))
        assertFalse(SettingsFallback.show(pageLoaded = false, pageHasButton = true))
    }
}
