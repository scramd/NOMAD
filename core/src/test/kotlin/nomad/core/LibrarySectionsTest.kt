package nomad.core

import kotlin.test.*
import nomad.core.demo.Demo
import nomad.core.model.Download
import nomad.core.model.DownloadKind
import nomad.core.model.LibraryGroup
import nomad.core.model.LibrarySort
import nomad.core.rules.*

class LibrarySectionsTest {
    private val state = Demo.state()

    @Test
    fun defaultSectionsKeepTheChosenSortWithinEachSection() {
        for (sort in LibrarySort.entries) {
            for (direction in listOf(1, -1)) {
                val ids = libList(state, LibraryFilter(sort = sort, direction = direction))
                val groups = libGroups(state, ids, LibraryGroup.NONE)
                assertEquals(listOf("", "Disabled"), groups.map { it.label })
                assertTrue(groups.none { it.collapsible })
                assertEquals(ids.filter { isOn(state, it) }, groups.first().ids)
                assertEquals(ids.filterNot { isOn(state, it) }, groups.last().ids)
            }
        }
    }

    @Test
    fun onlyMatchingRowsCountAndEmptySectionsHaveNoHeading() {
        fun groups(filter: String) =
            libGroups(
                state,
                libList(state, LibraryFilter(filter, query = "flares")),
                LibraryGroup.NONE,
            )
        assertTrue(groups("off").isEmpty())
        assertEquals("", groups("on").single().label)
        val other = state.copy(profileId = "hardcore")
        val matching = libList(other, LibraryFilter("off", query = "flares"))
        val disabled = libGroups(other, matching, LibraryGroup.NONE).single()
        assertEquals("Disabled", disabled.label)
        assertEquals(listOf("better-flares"), disabled.ids)
    }

    @Test
    fun updatesAreProfileSpecificButFirstInstallsShareProgress() {
        val update = Download("minimap", DownloadKind.UPDATE, "hardcore", "2", percent = 25)
        val install = Download("wingman", DownloadKind.INSTALL, "hardcore", "1", percent = 40)
        val s = state.copy(downloads = listOf(update, install))
        assertEquals("Update", modAction(s, "minimap").label)
        assertEquals(update, activeModDownload(s, "minimap", "hardcore"))
        assertEquals(25, modAction(s.copy(profileId = "hardcore"), "minimap").percent)
        assertEquals(40, modAction(s, "wingman").percent)
    }

    @Test
    fun placeholdersAndExplicitGroupsKeepTheirPlace() {
        val ids = listOf("fuel-planner", "here", "autopilot", "elsewhere")
        val groups = libGroups(state, ids, LibraryGroup.NONE, setOf("here"))
        assertEquals(listOf("here", "autopilot"), groups.first().ids)
        assertEquals(listOf("fuel-planner", "elsewhere"), groups.last().ids)

        val shared = state.copy(catalog = state.catalog.map { it.copy(authors = listOf("Team")) })
        val author =
            libGroups(shared, listOf("fuel-planner", "autopilot"), LibraryGroup.AUTHOR).single()
        assertEquals("Team", author.label)
        assertTrue(author.collapsible)
        assertEquals(listOf("fuel-planner", "autopilot"), author.ids)
    }
}
