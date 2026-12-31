package nomad.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import java.io.File
import nomad.core.model.AppState
import nomad.core.rules.*
import nomad.ui.*
import nomad.ui.kit.*

/** Each popup participates in the shell's first Escape step. */
@Composable
internal fun LibraryMenu(entries: () -> List<MenuEntry>, anchor: @Composable (() -> Unit) -> Unit) {
    val model = LocalApp.current
    var open by remember { mutableStateOf(false) }
    val dismiss = remember { { open = false } }
    DisposableEffect(open) {
        if (open) model.ui.dismissMenu = dismiss
        onDispose { if (model.ui.dismissMenu === dismiss) model.ui.dismissMenu = null }
    }
    Box {
        anchor { open = !open }
        Menu(open, dismiss, if (open) entries() else emptyList())
    }
}

/** Both selectors open the Library. Actions below the list belong to the name on the button. */
internal fun profileMenuItems(model: AppModel, s: AppState = model.store.state.value): List<MenuEntry> {
    val activeId = model.store.state.value.profileId
    return listOf(MenuEntry.Heading("View profile")) +
        s.profiles.map { p ->
            MenuEntry.Item(
                p.name,
                hint = mods(onCount(s, p.id)),
                icon = if (p.id == activeId) NnIcons.check else NnIcons.minus,
                action = { model.viewProfile(p.id) },
            )
        } +
        listOf(
            MenuEntry.Separator,
            MenuEntry.Item("New profile", icon = NnIcons.plus, action = { model.openOverlay("newprofile") }),
            MenuEntry.Separator,
            MenuEntry.Heading("Actions for ${shortName(s.profile().name)}"),
        ) +
        profileItems(model, s)
}

internal fun profileItems(model: AppModel, s: AppState): List<MenuEntry> = buildList {
    val p = s.profile()
    fun overlay(kind: String) = model.openOverlay(kind, p.id)
    if (p.id != model.store.state.value.profileId)
        add(MenuEntry.Item("Use this profile", icon = NnIcons.check) { model.useProfile(p.id) })
    add(MenuEntry.Item("Rename", icon = NnIcons.pencil) { model.startRename(p.id) })
    add(MenuEntry.Item("Make a copy", icon = NnIcons.copy) { model.copyProfile(p.id) })
    add(MenuEntry.Item("Share as a modpack", icon = NnIcons.share) { overlay("share") })
    add(
        MenuEntry.Item("Settings for this profile", icon = NnIcons.gear) {
            model.ui.go(Page.Settings)
            model.ui.settings.scope = "profile"
            model.ui.settings.profileId = p.id
            model.ui.settings.query = ""
        }
    )
    p.pack?.nextVersion?.let { next ->
        add(
            MenuEntry.Item("See what changes in $next", icon = NnIcons.box) {
                overlay("packupdate")
            }
        )
    }
    add(packAddressItem(model, p))
    if (followsPack(p))
        add(MenuEntry.Item("Stop following this pack", icon = NnIcons.unlink) { model.store.stopFollowingPack(p.id) })
    if (p.id != "default") {
        add(MenuEntry.Separator)
        add(
            MenuEntry.Item("Delete this profile", icon = NnIcons.trash, danger = true) {
                model.store.deleteProfile(p.id)
            }
        )
    }
}

/** [keys] is false where the Library's keys do not work, so the menu must not name them. */
internal fun modItems(
    model: AppModel,
    s: AppState,
    id: String,
    keys: Boolean = true,
): List<MenuEntry> = buildList {
    fun key(name: String) = name.takeIf { keys }
    val active = s.profileId == model.store.state.value.profileId
    add(MenuEntry.Item("Open details", hint = key("Enter"), icon = NnIcons.info) { model.ui.openMod(id) })
    add(
        MenuEntry.Item(
            if (isOn(s, id)) "Turn off" else "Turn on",
            hint = key("Space"),
            icon = if (isOn(s, id)) NnIcons.toggleOff else NnIcons.toggleOn,
        ) {
            model.store.toggle(id, s.profileId)
        }
    )
    if (hasUpdate(s, id)) {
        add(
            MenuEntry.Item("Update to ${availableVersion(s, id)?.version ?: s.mod(id).newestRelease?.version}", icon = NnIcons.up) {
                model.store.update(id, s.profileId)
            }
        )
        add(MenuEntry.Item("See what's new", icon = NnIcons.list) { model.ui.openMod(id, PanelTab.WhatsNew) })
    } else if (isPinned(s, id) && hasNewerVersion(s, id)) {
        add(
            MenuEntry.Item("Update to ${newerVersion(s, id)?.version}", icon = NnIcons.up) {
                model.store.update(id, s.profileId)
            }
        )
    }
    if (id in s.installed && s.mod(id).localFile == null && !packManaged(s, id)) {
        val pinned = isPinned(s, id)
        add(
            MenuEntry.Item(
                if (pinned) "Allow updates again" else "Keep this version",
                icon = NnIcons.check,
            ) {
                model.store.setPinned(id, !pinned, s.profileId)
            }
        )
    }
    if (active && s.mod(id).localFile != null)
        add(
            MenuEntry.Item("Replace the file", icon = NnIcons.file, enabled = !s.replacing(id)) {
                if (s.profileId == model.store.state.value.profileId) model.replaceLocal(id)
            }
        )
    add(MenuEntry.Separator)
    add(MenuEntry.Item("Open the mod folder", icon = NnIcons.folder) { model.openModFolder(id, s.profileId) })
    if (!active) return@buildList
    add(MenuEntry.Item("Open its settings file", icon = NnIcons.file) { model.openModSettings(id) })
    add(MenuEntry.Separator)
    add(
        MenuEntry.Item(
            if (s.settings.bool("showProfiles") && s.profiles.size > 1) "Uninstall (all profiles)"
            else "Uninstall",
            hint = key("Delete"),
            icon = NnIcons.trash,
            danger = true,
        ) {
            if (s.profileId == model.store.state.value.profileId) model.store.uninstall(listOf(id))
        }
    )
}

internal fun moreItems(model: AppModel, s: AppState): List<MenuEntry> =
    listOf(
        MenuEntry.Item("Import a modpack", icon = NnIcons.box) { model.importPack() },
        MenuEntry.Item("Share this profile as a modpack", icon = NnIcons.share) {
            model.openOverlay("share", s.profileId)
        },
    ) + if (s.profileId != model.store.state.value.profileId) emptyList() else listOf(
        MenuEntry.Separator,
        MenuEntry.Item("Look for updates", icon = NnIcons.refresh) { model.store.lookForUpdates() },
        MenuEntry.Item("Find the mod that breaks the game", icon = NnIcons.split) {
            model.openOverlay("trouble")
        },
        MenuEntry.Separator,
        MenuEntry.Item(
            "Open the mods folder",
            icon = NnIcons.folder,
            enabled = model.store.state.value.game.folder != null,
        ) {
            model.store.state.value.game.folder?.let { model.openPath(File(it, "BepInEx/plugins")) }
        },
    )

/** The row menu when the row is one of several selected mods: the actions of the selection bar. */
internal fun selectionItems(
    model: AppModel,
    s: AppState,
    picked: Set<String>,
    remove: (Set<String>) -> Unit,
    clear: () -> Unit,
): List<MenuEntry> = buildList {
    val ids = picked.toList()
    add(MenuEntry.Heading("${ids.size} selected"))
    add(MenuEntry.Item("Turn on", icon = NnIcons.toggleOn) { model.store.setOn(ids, true, s.profileId) })
    add(MenuEntry.Item("Turn off", icon = NnIcons.toggleOff) { model.store.setOn(ids, false, s.profileId) })
    val updates = ids.filter { hasUpdate(s, it) }
    if (updates.isNotEmpty())
        add(
            MenuEntry.Item("Update (${updates.size})", icon = NnIcons.up) {
                updates.forEach { model.store.update(it, s.profileId) }
            }
        )
    if (s.profileId == model.store.state.value.profileId) {
        add(MenuEntry.Separator)
        add(
            MenuEntry.Item(
                if (s.settings.bool("showProfiles") && s.profiles.size > 1) "Uninstall (all profiles)"
                else "Uninstall",
                hint = "Delete",
                icon = NnIcons.trash,
                danger = true,
            ) {
                remove(picked)
            }
        )
    }
    add(MenuEntry.Separator)
    add(MenuEntry.Item("Clear the selection", icon = NnIcons.x, action = clear))
}

/** Right-click on a mod in Browse. An installed mod gets the Library's menu. */
internal fun browseItems(model: AppModel, s: AppState, id: String): List<MenuEntry> {
    if (id in s.installed) return modItems(model, s, id, keys = false)
    val next = modAction(s, id)
    return buildList {
        add(MenuEntry.Item("Open details", icon = NnIcons.info) { model.ui.openMod(id) })
        next.action?.let { action ->
            add(
                MenuEntry.Item(next.label, icon = NnIcons.download, enabled = !next.disabled) {
                    model.perform(action, s.profileId)
                }
            )
        }
    }
}

/** The table and detail panel must offer the same profile-safe fixes. */
internal fun fixItems(model: AppModel, s: AppState, id: String, problem: Problem): List<MenuEntry> =
    problemFixes(s, id, problem)
        .filter { model.canPerform(it.action, s.profileId) }
        .map { fix ->
            MenuEntry.Item(fix.label, icon = fixIcon(fix), danger = fix.danger) {
                model.perform(fix.action, s.profileId)
            }
        }
        .ifEmpty { listOf(MenuEntry.Item("Use this profile to replace the file", enabled = false) {}) }

/** The icon for a problem's fix in its menu. */
internal fun fixIcon(fix: FixItem): androidx.compose.ui.graphics.vector.ImageVector =
    when (fix.action.kind) {
        nomad.core.model.ActionKind.RETRYAPPLY -> NnIcons.refresh
        nomad.core.model.ActionKind.TURNOFF -> NnIcons.toggleOff
        nomad.core.model.ActionKind.TURNON -> NnIcons.toggleOn
        nomad.core.model.ActionKind.INSTALL,
        nomad.core.model.ActionKind.REPAIRPROBLEM -> NnIcons.download
        nomad.core.model.ActionKind.UNINSTALL -> NnIcons.trash
        else -> NnIcons.info
    }

/** Set or change where the profile reads pack updates from. */
internal fun packAddressItem(model: AppModel, p: nomad.core.model.Profile): MenuEntry =
    MenuEntry.Item(
        if (p.pack?.followAddress != null) "Change the update address" else "Follow a modpack address",
        icon = NnIcons.link,
    ) {
        model.openOverlay("packaddress", p.id)
    }

/** Move up and Move down, beside dragging the profile in the sidebar. */
internal fun moveItems(model: AppModel, id: String): List<MenuEntry> {
    val profiles = model.store.state.value.profiles
    val i = profiles.indexOfFirst { it.id == id }
    return buildList {
        if (i > 0) add(MenuEntry.Item("Move up", icon = NnIcons.up) { model.store.moveProfile(id, i - 1) })
        if (i in 0 until profiles.size - 1)
            add(MenuEntry.Item("Move down", icon = NnIcons.down) { model.store.moveProfile(id, i + 1) })
    }
}
