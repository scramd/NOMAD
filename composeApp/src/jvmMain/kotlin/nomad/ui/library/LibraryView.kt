package nomad.ui.library

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import nomad.core.model.AppState
import nomad.core.model.LibraryGroup
import nomad.core.rules.LibraryModGroup
import nomad.core.rules.isOn

/** Snapshot view state, shared by mock addresses and the page. */
class LibraryView {
    var query by mutableStateOf("")
    var filter by mutableStateOf("all")
    var sort by mutableStateOf("name")
    var descending by mutableStateOf(false)
    var groupBy by mutableStateOf(LibraryGroup.NONE)
    var collapsedGroups by mutableStateOf(emptySet<String>())
    var selection by mutableStateOf(emptySet<String>())
    var focusedId by mutableStateOf(null as String?)
    var anchorId by mutableStateOf(null as String?)
    /** Mods added to the Library a moment ago, which stand out in the list. */
    var fresh by mutableStateOf(emptySet<String>())
    /**
     * Mods added a moment ago that do not stand out: they came into an empty Library, or into a new
     * profile made by a modpack import, where every mod is new.
     */
    var quiet = emptySet<String>()
    /** The new profile that a modpack import makes, and the pack's files it turns on there. */
    var quietProfile: String? = null
    var quietIds = emptySet<String>()

    fun isFresh(id: String) = id in fresh

    /** The player clicked or used the mod, so it no longer needs to stand out. */
    fun seen(id: String) {
        if (id in fresh) fresh = fresh - id
    }

    fun chooseGrouping(group: LibraryGroup) {
        groupBy = group
        collapsedGroups = emptySet()
        if (group == LibraryGroup.NONE && sort == "on") {
            sort = "name"
            descending = false
        }
    }

    fun toggleGroup(key: String) {
        collapsedGroups =
            if (key in collapsedGroups) collapsedGroups - key else collapsedGroups + key
    }
}

/** Match the lazy list, including its sticky column headings and any non-selectable rows. */
internal fun libraryRowIndices(groups: List<LibraryModGroup>, collapsed: Set<String>) =
    buildMap<String, Int> {
        var index = 1
        for (group in groups) {
            if (group.label.isNotEmpty()) index++
            if (group.collapsible && group.key in collapsed) continue
            for (id in group.ids) put(id, index++)
        }
    }

/** Only compare existing mods within one visit to one profile. Bulk changes have their own toast. */
@Composable
internal fun LibraryView.rememberToggledMod(s: AppState): String? {
    val profile = s.profileId
    var before by remember(profile) { mutableStateOf(s.installed) }
    var toggle by remember(profile) { mutableStateOf<Pair<String, Boolean>?>(null) }
    LaunchedEffect(profile, s.installed) {
        val previous = before
        val changed =
            s.installed.keys.filter { id ->
                id in previous && (previous[id]?.profiles?.get(profile)?.on == true) != isOn(s, id)
            }
        before = s.installed
        if (changed.isNotEmpty()) {
            changed.forEach { seen(it) }
            toggle = changed.singleOrNull()?.let { it to isOn(s, it) }
        } else toggle = toggle?.takeIf { it.first in s.installed }
    }
    LaunchedEffect(toggle) {
        if (toggle != null) {
            delay(2_500)
            toggle = null
        }
    }
    return toggle?.takeIf { (id, on) -> on == isOn(s, id) }?.first
}
