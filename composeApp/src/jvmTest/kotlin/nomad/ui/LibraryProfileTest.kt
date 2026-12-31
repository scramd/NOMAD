package nomad.ui

import androidx.compose.ui.input.key.Key
import kotlin.test.*
import kotlinx.serialization.json.JsonPrimitive
import nomad.core.rules.*
import nomad.ui.kit.MenuEntry
import nomad.ui.library.*

class LibraryProfileTest {
    @Test
    fun sidebarOpensASeparateLibraryAndOnlyExplicitUseChangesTheActiveProfile() {
        DialogScene("page=browse&q=flares").use { d ->
            val before = d.store.state.value
            d.click("Hardcore sim")
            assertEquals(Page.Library, d.model.ui.page)
            assertEquals(before.profileId, d.store.state.value.profileId)
            assertEquals(before.installed, d.store.state.value.installed)
            assertContains(d.controls(), "Turn on Better Flares")
            d.click("Turn on Better Flares")
            assertTrue(isOn(d.store.state.value, "better-flares", "hardcore"))
            d.click("Better Flares")
            assertFalse(d.controls().any { it.startsWith("Uninstall") })
            d.click("On in Hardcore sim") { it.minBy { point -> point.y } }
            assertFalse(isOn(d.store.state.value, "better-flares", "hardcore"))
            assertTrue(isOn(d.store.state.value, "better-flares", "default"))
            d.press(Key.One, ctrl = true)
            assertEquals("default", d.model.editingState().profileId)
            d.press(Key.Two, ctrl = true)
            assertEquals("hardcore", d.model.editingState().profileId)
            d.click("Use this profile")
            assertEquals("hardcore", d.store.state.value.profileId)
            assertFalse(isOn(d.store.state.value, "better-flares"))
        }
    }

    @Test
    fun libraryDropdownViewsByNameAndActivatesOnlyWithUseThisProfile() {
        DialogScene("page=library").use { d ->
            fun openLibraryMenu(name: String) = d.click(name) { it.minBy { point -> point.y } }
            openLibraryMenu("Default")
            assertFalse("Use this profile" in d.menu())
            d.click("Hardcore sim")
            assertEquals("hardcore", d.model.libraryState().profileId)
            assertEquals("default", d.store.state.value.profileId)

            d.click("Default") { it.maxBy { point -> point.y } } // Play box
            assertContains(d.menu(), "New profile")
            assertFalse("Use this profile" in d.menu())
            d.press(Key.Escape)
            openLibraryMenu("Hardcore sim")
            assertEquals("Use this profile", d.menu().dropWhile { it != "New profile" }.getOrNull(1))
            d.click("Use this profile")
            assertEquals("hardcore", d.store.state.value.profileId)
            assertFalse(d.store.state.value.gameStarting || d.store.state.value.gameRunning)
            assertTrue(d.menu().isEmpty())
            openLibraryMenu("Hardcore sim")
            assertFalse("Use this profile" in d.menu())
        }
    }

    @Test
    fun playUsesTheActiveProfileUnlessThePlayerExplicitlyChoosesAnother() {
        for (explicit in listOf(false, true)) {
            DialogScene("page=library&viewed=hardcore").use { d ->
                assertEquals("hardcore", d.model.libraryState().profileId)
                if (explicit) {
                    d.rightClick("Friday squad")
                    d.click("Play with this profile")
                } else d.click("Play")
                val active = d.store.state.value
                assertEquals(if (explicit) "friday" else "default", active.profileId)
                assertContains(d.toasts(), "Starting Nuclear Option with ${onCount(active)} mods")
            }
        }
    }

    @Test
    fun shortcutsAndBulkMenusOnlyChangeTheViewedProfile() {
        val ids = setOf("better-flares", "autopilot")
        DialogScene("page=library", { s -> s.copy(installed = s.installed.filterKeys { it in ids }) }).use { d ->
            d.click("Hardcore sim")
            d.press(Key.A, ctrl = true)
            assertEquals(ids, d.model.ui.library.selection)
            assertFalse("Uninstall" in d.controls())
            d.press(Key.Delete)
            assertEquals(ids, d.store.state.value.installed.keys)
            d.press(Key.Spacebar)
            assertTrue(ids.all { isOn(d.model.libraryState(), it) })
            d.rightClick("Better Flares")
            assertFalse(d.menu().any { it.startsWith("Uninstall") })
            d.click("Turn off")
            assertTrue(ids.none { isOn(d.model.libraryState(), it) })
            assertTrue(ids.all { isOn(d.store.state.value, it) })
            d.click("Turn on")
            assertTrue(ids.all { isOn(d.model.libraryState(), it) })
            d.click("Friday squad")
            assertTrue(d.model.ui.library.selection.isEmpty())
            assertNull(d.model.ui.library.focusedId)
        }
    }

    @Test
    fun paletteCommandsUseTheViewedProfile() {
        DialogScene("page=library").use { d ->
            d.click("Hardcore sim")
            d.press(Key.K, ctrl = true)
            d.type("Nuclear Minimap")
            d.press(Key.Enter, ctrl = true)
            assertFalse(isOn(d.model.libraryState(), "minimap"))
            assertTrue(isOn(d.store.state.value, "minimap"))
            assertEquals("default", d.store.state.value.profileId)
        }
    }

    @Test
    fun viewedProfileMenusDoNotOfferGlobalActionsOrActivePlacementFixes() = withModel { model ->
        val active = model.store.state.value.copy(applyProblems = mapOf("minimap" to "Locked"))
        model.viewProfile("hardcore")
        val s = model.libraryState(active)
        assertTrue(problems(active, "minimap").any { it.key == "placement" })
        assertFalse(problems(s, "minimap").any { it.key == "placement" })
        fun List<MenuEntry>.items() = filterIsInstance<MenuEntry.Item>()
        val local = modItems(model, s, "local-testhud").items()
        assertFalse(local.any { it.text.startsWith("Uninstall") || it.text in setOf("Replace the file", "Open its settings file") })
        val menu = modItems(model, s, "minimap").items()
        menu.first { it.text == "Keep this version" }.action()
        assertTrue(isPinned(model.libraryState(), "minimap"))
        assertFalse(isPinned(model.store.state.value, "minimap"))
        val more = moreItems(model, s).items()
        assertFalse(more.any { it.text == "Find the mod that breaks the game" || it.text == "Look for updates" })
        more.first { it.text == "Share this profile as a modpack" }.action()
        assertEquals("hardcore", model.ui.overlayProfileId)
    }

    @Test
    fun cancelOnlyAffectsTheProfileNamedByTheDownloadRow() {
        DialogScene("page=library&dl=minimap", { s ->
            val active = s.downloads.single()
            s.copy(downloads = listOf(active, active.copy(profile = "hardcore")))
        }).use { d ->
            d.click("2 downloads")
            assertContains(d.controls(), "Cancel Nuclear Minimap in Default")
            d.click("Cancel Nuclear Minimap in Hardcore sim")
            assertEquals("default", d.store.state.value.downloads.single().profile)
        }
    }

    @Test
    fun cancelOnlyAffectsTheVersionNamedByTheDownloadRow() {
        DialogScene("page=library&dl=minimap", { s ->
            val active = s.downloads.single()
            s.copy(downloads = listOf(active.copy(version = "1.0"), active.copy(version = "2.0")))
        }).use { d ->
            d.click("2 downloads")
            d.click("Cancel Nuclear Minimap 2.0 in Default")
            assertEquals("1.0", d.store.state.value.downloads.single().version)
        }
    }

    @Test
    fun externalActivationAndRemovalCannotLeaveAStaleLibraryTarget() {
        DialogScene("page=library").use { d ->
            d.click("Hardcore sim")
            d.store.useProfile("friday")
            d.settle()
            assertEquals("hardcore", d.model.libraryState().profileId)
            d.press(Key.DirectionDown)
            d.press(Key.Enter)
            assertNotNull(d.model.ui.panel)
            d.store.deleteProfile("hardcore")
            d.settle()
            assertEquals("friday", d.model.libraryState().profileId)
            assertNull(d.model.ui.panel)
            assertNull(d.model.ui.library.focusedId)
            assertFalse("Use this profile" in d.controls())
            d.click("Default")
            d.store.setSetting("showProfiles", JsonPrimitive(false))
            d.settle()
            assertEquals(d.store.state.value.profileId, d.model.libraryState().profileId)
            assertNull(d.model.ui.libraryProfileId)
        }
    }
}
