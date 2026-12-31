package nomad.ui

import androidx.compose.ui.input.key.Key
import kotlin.test.*
import nomad.core.model.LibraryGroup
import nomad.core.rules.LibraryModGroup
import nomad.ui.library.LibraryView
import nomad.ui.library.libraryRowIndices

class LibrarySectionsTest {
    @Test
    fun rowIndicesIncludeTheDividerAndSkipCollapsedRows() {
        val groups = listOf(
            LibraryModGroup("on", "", listOf("a", "waiting"), collapsible = false),
            LibraryModGroup("off", "Disabled", listOf("b"), collapsible = false),
        )
        assertEquals(
            mapOf("a" to 1, "waiting" to 2, "b" to 4),
            libraryRowIndices(groups, emptySet()),
        )
        val authors = listOf(
            LibraryModGroup("one", "One", listOf("a")),
            LibraryModGroup("two", "Two", listOf("b")),
        )
        assertEquals(mapOf("b" to 3), libraryRowIndices(authors, setOf("one")))
    }

    @Test
    fun leavingAnExplicitGroupDoesNotLeaveAHiddenSort() {
        val view = LibraryView()
        view.chooseGrouping(LibraryGroup.AUTHOR)
        view.toggleGroup("Author")
        view.sort = "on"
        view.descending = true
        view.chooseGrouping(LibraryGroup.NONE)
        assertTrue(view.collapsedGroups.isEmpty())
        assertEquals("name", view.sort)
        assertFalse(view.descending)
    }

    @Test
    fun togglesMoveTheSameRowAndOnlyItsLatestTagShows() {
        val ids = setOf("autopilot", "better-flares", "fuel-planner")
        DialogScene("page=library", { s -> s.copy(installed = s.installed.filterKeys { it in ids }) }).use { d ->
            val view = d.model.ui.library
            fun tags() = d.controls().filter { it == "Enabled" || it == "Disabled" }
            assertTrue(tags().isEmpty())
            d.clickText("Disabled (1)")
            assertNull(d.model.ui.panel)
            d.click("Turn off Autopilot Hold")
            assertEquals(listOf("Disabled"), tags())
            assertTrue(d.find("Better Flares").y < d.find("Autopilot Hold").y)
            d.clickText("Disabled (2)")
            d.click("Better Flares")
            d.press(Key.Escape)
            d.press(Key.MoveHome)
            assertEquals("better-flares", view.focusedId)
            d.press(Key.DirectionDown)
            assertEquals("autopilot", view.focusedId)
            d.press(Key.Spacebar)
            assertEquals(listOf("Enabled"), tags())
            assertEquals("autopilot", view.focusedId)
            assertTrue(d.find("Autopilot Hold").y < d.find("Better Flares").y)

            // Only Better Flares differs. Viewing that profile is not a toggle.
            d.click("Hardcore sim")
            assertContains(d.controls(), "Turn on Better Flares")
            assertTrue(tags().isEmpty())
        }
    }
}
