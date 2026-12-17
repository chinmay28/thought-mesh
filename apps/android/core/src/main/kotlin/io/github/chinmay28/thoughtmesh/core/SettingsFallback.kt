package io.github.chinmay28.thoughtmesh.core

/**
 * Whether the app draws its own small settings button over the page.
 *
 * The page's header has an ⚙ that opens the app's settings, but only a page
 * new enough to have one: a server older than that button (or any page
 * without it) would leave Settings out of reach inside the app. So the
 * button, when it mounts, says so over the bridge ([BridgeRequest.SettingsShown]),
 * and once a page has finished loading without having said so the app shows
 * its own. While the page is still loading, or the status screen is up (it
 * has a Settings button of its own), nothing is drawn.
 */
object SettingsFallback {
    /**
     * [pageLoaded]: the server's page has finished loading and is what is on
     * screen. [pageHasButton]: that page announced its own settings button.
     */
    fun show(pageLoaded: Boolean, pageHasButton: Boolean): Boolean = pageLoaded && !pageHasButton
}
