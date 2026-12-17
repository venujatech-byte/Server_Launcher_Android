package dev.serverlauncher.ui.nav

import org.junit.Assert.*
import org.junit.Test

class LauncherPreferencesTest {
    @Test fun rejectUnknownRoutesAndDuplicates() {
        assertEquals(listOf("Docker", "Files", "Services"),
            validatedShortcuts(listOf("Docker", "Files", "invalid", "Docker", "Security", "Services", "Console")))
        assertEquals(emptyList<String>(), validatedShortcuts(listOf("", "Placeholder", "Add")))
    }

    @Test fun startupNeverDispatchesActionsOrMutations() {
        assertEquals(listOf(Page.Home, Page.Servers, Page.Console, Page.Docker, Page.System, Page.Apps), initialPages)
        assertFalse(Page.Review in initialPages)
        assertFalse(Page.Power in initialPages)
    }
}
