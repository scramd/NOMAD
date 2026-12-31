package nomad.core

import kotlin.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonPrimitive
import nomad.core.demo.Demo
import nomad.core.io.*
import nomad.core.model.*
import nomad.core.rules.*
import nomad.core.store.AppStore

@OptIn(ExperimentalCoroutinesApi::class)
class InactiveProfileTest {
    private val profiles = listOf("default", "other")
    private val initial =
        readyState(
                listOf(
                    testMod("a", ModVersion("1.0.0"), ModVersion("2.0.0")),
                    testMod("b", ModVersion("1.0.0"), ModVersion("2.0.0")),
                ),
                installedMod("a", profiles = profiles),
                installedMod("b", profiles = profiles),
                profiles = profiles,
            )
            .copy(game = GameInfo("fake"), deferredModChange = true)

    private val downloads = GatedDownloads()
    private val running = MutableStateFlow(false)
    private val placementErrors = MutableStateFlow(emptyMap<String, String>())
    private val conflicts = MutableStateFlow(emptyMap<String, Set<String>>())
    private val applied = mutableListOf<GamePlan>()
    private var loaderInstalls = 0
    private var saved: AppState? = null

    private fun TestScope.store(state: AppState = initial): AppStore {
        val io = Demo.io()
        val folder =
            object : GameFolder by io.gameFolder {
                override val applyProblems = placementErrors
                override val placementConflicts = conflicts
                override val applySucceeded
                    get() = placementErrors.value.isEmpty()

                override suspend fun apply(plan: GamePlan) {
                    applied += plan
                }

                override suspend fun installLoader(folder: String) {
                    loaderInstalls++
                }
            }
        val persistence =
            object : StatePersistence {
                override suspend fun load() = saved

                override suspend fun save(state: AppState) {
                    saved = state
                }
            }
        val launcher =
            object : GameLauncher by io.launcher {
                override val running = this@InactiveProfileTest.running
            }
        return AppStore(
            state,
            io.copy(
                gameFolder = folder,
                launcher = launcher,
                downloader = downloads,
                persistence = persistence,
            ),
            backgroundScope,
        )
    }

    private fun assertPending(store: AppStore) {
        assertEquals("default", store.state.value.profileId)
        assertTrue(store.state.value.deferredModChange)
        assertTrue(applied.isEmpty(), "Unexpected game folder changes: $applied")
        assertEquals(0, loaderInstalls)
    }

    @Test
    fun switchesAndBulkUndoPersistWithoutRetryingTheActiveProfile() = runTest {
        val store =
            store(
                initial.copy(
                    settings =
                        SettingsValues(general = mapOf("showProfiles" to JsonPrimitive(true)))
                )
            )
        store.paletteToggle("a", "other")
        assertEquals("a is off in other", store.state.value.toasts.last().text)
        store.setOn(listOf("a", "b"), true, "other")
        assertEquals("Turned on 2 mods in other", store.state.value.toasts.last().text)
        runCurrent()
        assertTrue(isOn(store.state.value, "a", "other"))
        store.undo()
        advanceTimeBy(500)
        val persisted = assertNotNull(saved)
        assertFalse(isOn(persisted, "a", "other"))
        assertTrue(isOn(persisted, "b", "other"))
        assertEquals(gamePlan(initial), gamePlan(persisted))
        assertPending(store)

        store.useProfile("other")
        runCurrent()
        assertEquals("other", applied.single().profileId)
        assertEquals(mapOf("b" to "1.0.0"), applied.single().versions)
        assertFalse(store.state.value.deferredModChange)
    }

    @Test
    fun editingWhileRunningDoesNotScheduleAnApplyOnExit() = runTest {
        running.value = true
        val store = store(initial.copy(deferredModChange = false))
        runCurrent()
        store.toggle("a", "other")
        runCurrent()
        assertFalse(store.state.value.deferredModChange)
        running.value = false
        runCurrent()
        assertTrue(applied.isEmpty())
        assertEquals(0, loaderInstalls)
    }

    @Test
    fun profileSwitchWhileRunningHidesOldWarningsUntilTheNextPlacement() = runTest {
        checkDeferredSwitch("default") {
            it.useProfile("other")
            "other"
        }
    }

    @Test
    fun copyingWhileRunningClearsThePreviousProfilesReports() = runTest {
        checkDeferredSwitch("default") { it.copyProfile("other") }
    }

    @Test
    fun deletingTheActiveProfileWhileRunningClearsItsReports() = runTest {
        checkDeferredSwitch("other") {
            it.deleteProfile("other")
            "default"
        }
    }

    private fun TestScope.checkDeferredSwitch(from: String, switch: (AppStore) -> String) {
        running.value = true
        placementErrors.value = mapOf("a" to "Locked")
        conflicts.value = mapOf("a" to setOf("b"))
        val store = store(initial.copy(profileId = from, deferredModChange = false))
        runCurrent()
        assertEquals(placementErrors.value, store.state.value.applyProblems)
        assertEquals(conflicts.value, store.state.value.placementConflicts)
        val target = switch(store)
        assertNotEquals(from, target)
        assertEquals(target, store.state.value.profileId)
        runCurrent()
        assertTrue(store.state.value.applyProblems.isEmpty())
        assertTrue(store.state.value.placementConflicts.isEmpty())
        assertTrue(store.state.value.deferredModChange)
        assertTrue(applied.isEmpty())

        // The second profile hits the same problem, so neither StateFlow emits again.
        running.value = false
        runCurrent()
        assertEquals(target, applied.single().profileId)
        assertEquals(placementErrors.value, store.state.value.applyProblems)
        assertEquals(conflicts.value, store.state.value.placementConflicts)
    }

    @Test
    fun inactiveTurnOnDoesNotRequestALoaderForAnAlreadyQueuedActiveEdit() = runTest {
        val store = store()
        store.toggle("a")
        store.toggle("b", "other")
        store.toggle("b", "other")
        runCurrent()
        assertEquals(mapOf("b" to "1.0.0"), applied.single().versions)
        assertEquals(0, loaderInstalls)
    }

    @Test
    fun updateAllCachedDowngradeAndRepairUseOnlyTheTargetVersionsAndPins() = runTest {
        val store = store()
        store.setPinned("b", true, "other")
        store.updateAll("other")
        runCurrent()
        assertEquals(listOf("a/2.0.0"), downloads.started)
        downloads.finish("a/2.0.0")
        runCurrent()
        assertEquals("Updated a to 2.0.0 in other", store.state.value.toasts.last().text)
        assertEquals("2.0.0", verOf(store.state.value, "a", "other"))
        assertEquals("1.0.0", verOf(store.state.value, "a"))
        assertFalse(isPinned(store.state.value, "b"))
        store.repair("a", p = "other")
        runCurrent()
        assertEquals(listOf("a/2.0.0", "a/2.0.0"), downloads.started)
        downloads.finish("a/2.0.0")
        runCurrent()
        store.changeVersion("a", "1.0.0", "other")
        runCurrent()
        assertTrue(isPinned(store.state.value, "a", "other"))
        assertEquals("1.0.0", verOf(store.state.value, "a", "other"))
        assertEquals(
            initial.installed["a"]?.profiles?.get("default"),
            store.state.value.installed["a"]?.profiles?.get("default"),
        )
        assertPending(store)
    }

    @Test
    fun installResolvesNestedDependenciesInTheTargetProfileAndUndoDoesNotDeploy() = runTest {
        val a = initial.installed.getValue("a")
        val other =
            a.copy(
                versions = a.versions + "2.0.0",
                profiles = a.profiles + ("other" to ProfileMod(false, "2.0.0")),
            )
        val state =
            initial.copy(
                catalog =
                    listOf(
                        testMod("parent", needing("1.0.0", PackageReference("a"))),
                        testMod(
                            "a",
                            ModVersion("1.0.0"),
                            needing("2.0.0", PackageReference("leaf")),
                        ),
                        testMod("leaf", ModVersion("1.0.0")),
                    ),
                installed = mapOf("a" to other),
            )
        val store = store(state)
        store.install("parent", p = "other")
        runCurrent()
        downloads.finish("parent/1.0.0", "leaf/1.0.0")
        runCurrent()
        for (id in listOf("parent", "leaf")) {
            assertTrue(isOn(store.state.value, id, "other"))
            assertFalse(isOn(store.state.value, id))
        }
        assertTrue(isOn(store.state.value, "a", "other"))
        store.undo()
        runCurrent()
        assertEquals(state.installed, store.state.value.installed)
        assertPending(store)
    }

    @Test
    fun undoLocalAddDoesNotUninstallAModAnotherProfileNowUses() = runTest {
        val store = store()
        store.addLocal("Example.dll", "other")
        runCurrent()
        assertTrue(store.state.value.toasts.last().text.endsWith("turned it on in other"))
        assertTrue(isOn(store.state.value, "local-example", "other"))
        assertFalse(isOn(store.state.value, "local-example"))
        assertPending(store)
        store.toggle("local-example")
        runCurrent()
        assertEquals(1, applied.size)
        store.undo()
        runCurrent()
        assertTrue(isOn(store.state.value, "local-example"))
        assertFalse(isOn(store.state.value, "local-example", "other"))
        assertEquals(1, applied.size)
    }

    @Test
    fun undoPreservesAnotherProfilesOffButPinnedTargetAndOffNondefaultDependency() = runTest {
        val store =
            store(
                initial.copy(
                    catalog =
                        listOf(
                            testMod("parent", needing("1.0.0", PackageReference("dep", "1.0.0"))),
                            testMod("dep", ModVersion("1.0.0"), ModVersion("2.0.0")),
                        ),
                    installed = emptyMap(),
                )
            )
        store.install("parent", p = "other")
        runCurrent()
        downloads.finish("parent/1.0.0", "dep/1.0.0")
        runCurrent()
        store.setPinned("parent", true)
        store.changeVersion("dep", "2.0.0")
        runCurrent()
        downloads.finish("dep/2.0.0")
        runCurrent()
        val beforeUndo = applied.toList()
        store.undo()
        runCurrent()
        val mods = store.state.value.installed
        assertEquals(
            ProfileMod(false, "1.0.0", pinned = true),
            mods["parent"]?.profiles?.get("default"),
        )
        assertEquals(ProfileMod(false, "2.0.0"), mods["dep"]?.profiles?.get("default"))
        assertFalse(isOn(store.state.value, "parent", "other"))
        assertFalse(isOn(store.state.value, "dep", "other"))
        assertEquals(beforeUndo, applied)
    }

    private val dependentInstall =
        initial.copy(
            catalog =
                listOf(
                    testMod("x", ModVersion("1")),
                    testMod("y", needing("1", PackageReference("x"))),
                ),
            installed = emptyMap(),
        )

    private fun TestScope.undoWhileNeededBy(profile: String) {
        val store = store(dependentInstall)
        store.install("x", p = "other")
        runCurrent()
        downloads.finish("x/1")
        runCurrent()
        store.install("y", p = profile)
        runCurrent()
        assertEquals(listOf("x/1", "y/1"), downloads.started)
        store.undo()
        runCurrent()
        assertTrue("x" in store.state.value.installed)
        assertEquals(profile == "other", isOn(store.state.value, "x", "other"))
        assertPending(store)
        downloads.finish("y/1")
        runCurrent()
        for (id in listOf("x", "y")) assertTrue(isOn(store.state.value, id, profile))
    }

    @Test
    fun undoKeepsTheTargetForAPendingInstallInAnotherProfile() = runTest {
        undoWhileNeededBy("default")
    }

    @Test
    fun undoKeepsTheTargetOnForAPendingInstallInTheSameProfile() = runTest {
        undoWhileNeededBy("other")
    }

    @Test
    fun undoOfSecondSharedInstallRestoresOnlyItsChoiceAndFirstUndoRemovesTheMod() = runTest {
        val store =
            store(
                dependentInstall.copy(
                    profiles = dependentInstall.profiles + Profile("third", "third")
                )
            )
        store.install("x", p = "other")
        store.install("x", p = "third")
        runCurrent()
        assertEquals(listOf("x/1"), downloads.started)
        downloads.finish("x/1")
        runCurrent()
        val undos = store.state.value.toasts.filter { it.action == "Undo" }
        assertEquals(2, undos.size)
        val first = undos.first().text.substringAfterLast(" in ")
        val second = undos.last().text.substringAfterLast(" in ")
        assertEquals(setOf("other", "third"), setOf(first, second))
        store.toggle("x", first)
        store.runToast(undos.last().id)
        runCurrent()
        val entry = store.state.value.installed.getValue("x")
        assertEquals(ProfileMod(false, "1"), entry.profiles[first])
        assertEquals(ProfileMod(false, "1"), entry.profiles[second])
        store.runToast(undos.first().id)
        runCurrent()
        assertFalse("x" in store.state.value.installed)
        assertPending(store)
    }

    @Test
    fun undoRestoresTheTargetsVersionAndPinFromCommitTime() = runTest {
        val store = store(initial.copy(installed = emptyMap()))
        store.install("a", p = "other")
        store.importPack(
            Pack("Test", "Tester", "1", listOf(PackItem(PackKind.VER, "a", "1.0.0"))),
            ImportMode.ADD,
        )
        runCurrent()
        downloads.finish("a/1.0.0")
        runCurrent()
        store.setPinned("a", true, "other")
        downloads.finish("a/2.0.0")
        runCurrent()
        assertTrue(isOn(store.state.value, "a", "other"))
        assertEquals("2.0.0", verOf(store.state.value, "a", "other"))
        store.undo()
        runCurrent()
        val choices = store.state.value.installed.getValue("a").profiles
        assertEquals(ProfileMod(false, "1.0.0", pinned = true), choices["other"])
        assertEquals(ProfileMod(true, "1.0.0"), choices["default"])
    }

    @Test
    fun cancellationMatchesTheExactVersionInBothBatchAndRepairJobs() = runTest {
        val store = store()
        store.repair("a", p = "other")
        store.update("a", "other")
        runCurrent()
        store.cancelDownload("a", "other", "2.0.0")
        runCurrent()
        assertEquals(listOf("a/2.0.0"), downloads.cancelled)
        assertEquals("1.0.0", store.state.value.downloads.single().version)

        store.update("a", "other")
        runCurrent()
        store.cancelDownload("a", "other", "1.0.0")
        runCurrent()
        assertEquals(listOf("a/2.0.0", "a/1.0.0"), downloads.cancelled)
        assertEquals("2.0.0", store.state.value.downloads.single().version)
        downloads.finish("a/2.0.0")
        runCurrent()
        assertEquals("2.0.0", verOf(store.state.value, "a", "other"))
        assertPending(store)
    }

    @Test
    fun cancellingADependencyOnlyStopsTheSelectedProfilesBatch() = runTest {
        val store = store(dependentInstall)
        store.install("y")
        store.install("y", p = "other")
        runCurrent()
        store.cancelDownload("x", "default")
        runCurrent()
        assertTrue(downloads.cancelled.isEmpty())
        assertEquals(listOf("x/1", "y/1"), downloads.started.sorted())
        val remaining = store.state.value.downloads
        assertEquals(setOf("x", "y"), remaining.map { it.id }.toSet())
        assertTrue(remaining.all { it.profile == "other" })
        downloads.finish("x/1", "y/1")
        runCurrent()
        for (id in listOf("x", "y")) {
            assertTrue(isOn(store.state.value, id, "other"))
            assertFalse(isOn(store.state.value, id))
        }
        assertPending(store)
    }

    @Test
    fun cancellingARepairKeepsAnotherProfilesSharedTransfer() = runTest {
        val store = store()
        store.repair("a")
        store.repair("a", p = "other")
        runCurrent()
        store.cancelDownload("a", "default")
        runCurrent()
        assertEquals(listOf("a/1.0.0"), downloads.started)
        assertTrue(downloads.cancelled.isEmpty())
        downloads.finish("a/1.0.0")
        runCurrent()
        val remaining = store.state.value.downloads.single()
        assertEquals("other", remaining.profile)
        assertEquals(DownloadStatus.COMPLETE, remaining.status)
        assertPending(store)
    }

    @Test
    fun packChangesAndDeleteUndoLeaveTheActiveBrokenModTestAlone() = runTest {
        val other = Profile("other", "Other", PackInfo("Tester", "1", mods = listOf("a")))
        val state = startTrouble(initial.copy(profiles = listOf(initial.profile(), other)))
        val store = store(state)
        store.updatePack(Pack("Test", "Tester", "2", emptyList()), "other")
        assertFalse(isOn(store.state.value, "a", "other"))
        val local = store.io.modStore.addLocal("Extra.dll")
        store.addPreparedLocalMods(listOf(local))
        store.importPack(
            Pack("Test", "Tester", "3", listOf(PackItem(PackKind.VER, "a", "1.0.0"))),
            ImportMode.ADD,
            includedLocals = listOf(local.first.id),
            addTo = "other",
        )
        runCurrent()
        assertTrue(isOn(store.state.value, "a", "other"))
        assertTrue(isOn(store.state.value, local.first.id, "other"))
        assertFalse(isOn(store.state.value, local.first.id))
        store.deleteProfile("other")
        store.undo()
        runCurrent()
        assertEquals("2", store.state.value.profile("other").pack?.version)
        assertEquals(state.trouble, store.state.value.trouble)
        assertPending(store)
    }
}
