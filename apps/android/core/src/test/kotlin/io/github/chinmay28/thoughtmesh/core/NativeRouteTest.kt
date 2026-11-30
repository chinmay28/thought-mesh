package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeRouteTest {
    @Test
    fun theWebClientsPathsOpenTheSamePlaceNatively() {
        assertEquals(NativeRoute.Today, NativeRoute.parse(AppLinks.TODAY))
        assertEquals(NativeRoute.Home(compose = true), NativeRoute.parse(AppLinks.NEW_NOTE))
        assertEquals(NativeRoute.Home(), NativeRoute.parse("/"))
        assertEquals(NativeRoute.Home(folder = "Money"), NativeRoute.parse("/?folder=Money"))
        assertEquals(NativeRoute.Note("journal/2026-11-28.md"), NativeRoute.parse(AppLinks.note("journal/2026-11-28.md")))
        assertEquals(NativeRoute.Note("ideas/A b+c.md"), NativeRoute.parse(AppLinks.note("ideas/A b+c.md")))
        assertEquals(NativeRoute.Graph, NativeRoute.parse("/graph"))
        assertEquals(NativeRoute.Folders, NativeRoute.parse("/folders"))
        assertEquals(NativeRoute.Sync, NativeRoute.parse("/sync"))
    }

    @Test
    fun anythingUnsafeIsHome() {
        assertEquals(NativeRoute.Home(), NativeRoute.parse("//evil.test/notes/x"))
        assertEquals(NativeRoute.Home(), NativeRoute.parse(null))
        assertEquals(NativeRoute.Home(), NativeRoute.parse("/notes/../x"))
    }
}
