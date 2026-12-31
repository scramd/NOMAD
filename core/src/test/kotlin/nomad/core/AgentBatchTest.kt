package nomad.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import nomad.core.agent.*
import nomad.core.demo.Demo
import nomad.core.io.*
import nomad.core.io.real.*
import nomad.core.model.*
import nomad.core.store.*

class AgentBatchTest {
    private val home = Files.createTempDirectory("nomad-batch-test-")
    private val game = home.resolve("game").createDirectories()
    private val plugins = game.resolve("BepInEx/plugins")
    private val payloads = RealModStore(home)
    private val persistence = RealPersistence(home)

    @AfterTest fun cleanup() = deleteTree(home)

    private fun dll(name: String, marker: Byte = 0): Path =
        home.resolve(name).also { file ->
            file.writeBytes(
                ByteArray(128).also {
                    it[0] = 77
                    it[1] = 90
                    it[60] = 64
                    it[64] = 80
                    it[65] = 69
                    it[127] = marker
                }
            )
        }

    private fun Path.request(on: Boolean = true) = AgentFile(toString(), digest(this), on)

    private fun Path.replacing(id: String) = AgentFile(toString(), digest(this), replace = id)

    // Set NOMAD_TEST_CLIENT to the built launcher to include native stdin/stdout in this test.
    private fun cli(
        command: String,
        data: JsonObject = JsonObject(emptyMap()),
        ok: Boolean = true,
    ): JsonObject {
        val args = arrayOf(command, "--json", "--stdin")
        val launcher = System.getenv("NOMAD_TEST_CLIENT")
        val bytes = data.toString().encodeToByteArray()
        val out = java.io.ByteArrayOutputStream()
        val code =
            if (launcher == null) {
                agentCli(args, home, bytes.inputStream(), java.io.PrintStream(out))
            } else {
                val builder = ProcessBuilder(launcher, "agent", *args)
                builder.environment()["NOMAD_HOME"] = home.toString()
                val child = builder.start()
                child.outputStream.use { it.write(bytes) }
                child.inputStream.use { it.copyTo(out) }
                child.waitFor()
            }
        val result = Json.parseToJsonElement(out.toString(Charsets.UTF_8)).jsonObject
        assertEquals(ok, code == 0, "Request $command: ${result["error"]}")
        assertEquals(ok, result["ok"]?.jsonPrimitive?.boolean)
        return result
    }

    @Test
    fun cliDeploysAndChecksBatchWhileTheSameManagerStaysOpen() = fixture {
        val builds = (1..10).map { dll("Build $it.dll", it.toByte()).request() }
        AgentAccess(this, home).use { access ->
            access.start("test", setOf(Permission.READ, Permission.IMPORT, Permission.TOGGLE), 15)
            assertTrue("batch" in cli("help").getValue("commands").jsonObject)
            assertEquals(1, cli("status").getValue("profiles").jsonArray.size)
            val request = buildJsonObject { put("imports", Json.encodeToJsonElement(builds)) }
            val denied = JsonObject(request + ("profile" to JsonPrimitive("default")))
            cli("batch", denied, false)
            assertTrue(state.value.installed.isEmpty())
            val ids = cli("batch", request).getValue("imported").jsonArray
            assertEquals(10, ids.size)
            assertEquals(
                10,
                cli("inspect").getValue("mods").jsonArray.count {
                    it.jsonObject.getValue("on").jsonPrimitive.boolean
                },
            )
            assertTrue(gamePlan(state.value, "default").versions.isEmpty())
            builds.zip(ids).forEach { (file, id) ->
                val destination =
                    plugins.resolve(id.jsonPrimitive.content).resolve(Path.of(file.path).name)
                assertEquals(file.sha256, digest(destination))
            }
            access.stop()
            cli("status", ok = false)
        }
    }

    private fun fixture(
        catalog: List<CatalogMod> = emptyList(),
        downloader: Downloader = Demo.io().downloader,
        profiles: List<Profile> = listOf(Profile("default", "Default"), Profile("test", "Test")),
        installed: Map<String, InstalledMod> = emptyMap(),
        running: () -> Boolean = { false },
        test: suspend AppStore.() -> Unit,
    ) = runBlocking {
        game.resolve("NuclearOption.exe").createFile()
        game.resolve("BepInEx/core").createDirectories().resolve("BepInEx.dll").writeText("loader")
        val folder = RealGameFolder(home, payloads, downloader, running = running)
        val io =
            Demo.io()
                .copy(
                    modStore = payloads,
                    gameFolder = folder,
                    persistence = persistence,
                    settingsFile = persistence,
                    downloader = downloader,
                )
        val store =
            AppStore(
                AppState(
                    catalog = catalog,
                    game = folder.inspect(game.toString()),
                    profiles = profiles,
                    installed = installed,
                    profileId = "test",
                ),
                io,
            )
        try {
            store.test()
        } finally {
            store.shutdown()
        }
    }

    @Test
    fun cliReplacesInPlaceAndRequiresImportAndVersion() =
        fixture(profiles = listOf(Profile("test", "Test"))) {
            val old = dll("Pilot.Core.dll", 1)
            val id = agentBatch("test", AgentBatch(imports = listOf(old.request()))) {}.single()
            val build = dll("Pilot.Core.dll", 2).replacing(id)
            val args = buildJsonObject { put("imports", Json.encodeToJsonElement(listOf(build))) }
            AgentAccess(this, home).use { access ->
                for (permission in listOf(Permission.IMPORT, Permission.VERSION)) {
                    access.start("test", setOf(permission), 15)
                    assertContains(
                        cli("batch", args, false).getValue("error").jsonPrimitive.content,
                        "Permission required",
                    )
                    access.stop()
                }
                access.start(
                    "test",
                    setOf(Permission.READ, Permission.IMPORT, Permission.VERSION),
                    15,
                )
                val help = cli("help").getValue("commands").jsonObject.getValue("batch").jsonObject
                assertContains(help.getValue("example").toString(), "replace")
                assertEquals(
                    id,
                    cli("batch", args).getValue("imported").jsonArray.single().jsonPrimitive.content,
                )
                val row = cli("inspect").getValue("mods").jsonArray.single().jsonObject
                assertEquals(id, row.getValue("id").jsonPrimitive.content)
                assertTrue(row.getValue("on").jsonPrimitive.boolean)
                assertEquals(build.sha256, digest(plugins.resolve(id).resolve(old.name)))
                assertContains(
                    cli("batch", args, false).getValue("error").jsonPrimitive.content,
                    "identical",
                )
            }
        }

    @Test
    fun replacementsAndNewImportsShareOneDeployment() = fixture {
        val old =
            listOf(
                dll("a.dll", 1).request(),
                dll("b.dll", 2).request(false),
                dll("c.dll", 3).request(),
            )
        val (a, b, c) = agentBatch("test", AgentBatch(imports = old)) {}
        val first = dll("renamed.dll", 4).replacing(a)
        val second = dll("b.dll", 5).replacing(b)
        val added = dll("new.dll", 6).request()
        val batch = AgentBatch(imports = listOf(first, added, second), disable = listOf(c))
        val ids = agentBatch("test", batch, allProfiles = true) {}
        val saved = assertNotNull(persistence.load())
        assertEquals(listOf(a, localModId(Path.of(added.path), added.sha256), b), ids)
        assertEquals(4, saved.catalog.size)
        assertEquals("renamed.dll", saved.mod(a).localFile)
        assertEquals("a", saved.mod(a).name)
        assertEquals(setOf(a, ids[1]), gamePlan(saved).versions.keys)
        assertEquals(first.sha256, digest(plugins.resolve(a).resolve("renamed.dll")))
        assertFalse(plugins.resolve(a).resolve("a.dll").exists())
        assertFalse(plugins.resolve(b).exists())
        assertFalse(plugins.resolve(c).exists())
        val version = saved.installed.getValue(b).profiles.getValue("test").version
        assertEquals(second.sha256, digest(payloads.version(b, version).resolve("b.dll")))
        val enabled = dll("b.dll", 7).replacing(b)
        agentBatch(
            "test",
            AgentBatch(imports = listOf(enabled), enable = listOf(b)),
            allProfiles = true,
        ) {}
        assertEquals(enabled.sha256, digest(plugins.resolve(b).resolve("b.dll")))
    }

    @Test
    fun oneProfileCannotChangeAnotherProfilesFile() = fixture {
        val old = dll("old.dll", 1).request()
        val id = agentBatch("test", AgentBatch(imports = listOf(old))) {}.single()
        val other = newProfile("Other", copyCurrent = true, activate = false)
        val off = newProfile("Off", copyCurrent = false, activate = false)
        val before = state.value.installed.getValue(id)
        val build = dll("new.dll", 2).replacing(id)
        val args = buildJsonObject {
            put("profile", "test")
            put("imports", Json.encodeToJsonElement(listOf(build)))
        }
        val grant = Grant("test", setOf(Permission.IMPORT, Permission.VERSION), Long.MAX_VALUE)
        val error = assertFailsWith<AgentBatchError> { dispatch(this, grant, "batch", args) {} }
        assertContains(error.message!!, "All profiles")
        assertEquals(before, state.value.installed[id])
        assertEquals(old.sha256, digest(plugins.resolve(id).resolve("old.dll")))
        dispatch(this, grant.copy(profileId = null), "batch", args) {}
        val after = assertNotNull(persistence.load()).installed.getValue(id)
        assertNotEquals(before.defaultVersion, after.defaultVersion)
        assertEquals(ProfileMod(true, after.defaultVersion), after.profiles[other])
        assertEquals(ProfileMod(false, after.defaultVersion), after.profiles[off])
    }

    @Test
    fun invalidReplacementsLeaveTheLibraryAndGameAlone() {
        val managed = dll("managed.dll", 1)
        val managedId = localModId(managed, digest(managed))
        val pack = PackInfo("test", "1", mods = listOf(managedId))
        val registry = InstalledMod("registry", versions = setOf("1"), defaultVersion = "1")
        fixture(
            profiles = listOf(Profile("default", "Default", pack), Profile("test", "Test")),
            installed = mapOf(registry.id to registry),
        ) {
            val old = dll("old.dll", 2)
            val id =
                agentBatch(
                        "test",
                        AgentBatch(imports = listOf(old.request(), managed.request(false))),
                    ) {}
                    .first()
            val before = state.value.installed
            val build = dll("next.dll", 3).replacing(id)
            suspend fun denied(message: String, vararg files: AgentFile) {
                val error =
                    assertFailsWith<AgentBatchError> {
                        agentBatch(
                            "test",
                            AgentBatch(imports = files.toList()),
                            allProfiles = true,
                        ) {}
                    }
                assertContains(error.message!!, message)
                assertEquals(before, state.value.installed)
                assertEquals(digest(old), digest(plugins.resolve(id).resolve(old.name)))
            }
            denied("Unknown", build.copy(replace = "absent"))
            denied("registry", build.copy(replace = registry.id))
            denied("pack", build.copy(replace = managedId))
            denied("only once", build, build)
            denied("identical", dll("same-bytes.dll", 2).replacing(id))
            denied("not on", build.copy(on = false))
            denied("not on", build.copy(on = true))
            val selection = AgentVersion(id, before.getValue(id).defaultVersion)
            val conflict = AgentBatch(imports = listOf(build), versions = listOf(selection))
            assertContains(
                assertFailsWith<AgentBatchError> {
                        agentBatch("test", conflict, allProfiles = true) {}
                    }
                    .message!!,
                "select a version",
            )
            denied("SHA-256", build.copy(sha256 = digest(old)))
        }
    }

    @Test
    fun failedSecondPlacementRestoresTheFirstAndDoesNotSaveTheBatch() = fixture {
        val old = listOf(dll("a.dll", 1).request(), dll("b.dll", 2).request())
        val ids = agentBatch("test", AgentBatch(imports = old)) {}
        val before = state.value.installed
        val builds =
            ids.mapIndexed { i, id ->
                dll(Path.of(old[i].path).name, (i + 3).toByte()).replacing(id)
            }
        val batch = AgentBatch(imports = builds)
        var sawFirst = false
        DiskFaults.beforeMove = { target ->
            if (target == plugins.resolve(ids[1])) {
                sawFirst = digest(plugins.resolve(ids[0]).resolve("a.dll")) == builds[0].sha256
                throw java.nio.file.AccessDeniedException(target.toString())
            }
        }
        try {
            assertFailsWith<AgentBatchError> { agentBatch("test", batch, allProfiles = true) {} }
        } finally {
            DiskFaults.beforeMove = {}
        }
        assertTrue(sawFirst)
        assertEquals(before, state.value.installed)
        assertEquals(before, persistence.load()?.installed)
        for ((file, id) in old.zip(ids)) assertEquals(
            file.sha256,
            digest(plugins.resolve(id).resolve(Path.of(file.path).name)),
        )
        assertEquals(ids, agentBatch("test", batch, allProfiles = true) {})
    }

    @Test
    fun blockedRollbackRequiresRecoveryOfTheOriginalProfile() {
        var running = false
        fixture(running = { running }) {
            val old = listOf(dll("a.dll", 1).request(), dll("b.dll", 2).request())
            val ids = agentBatch("test", AgentBatch(imports = old)) {}
            val before = state.value.installed
            val batch =
                AgentBatch(
                    imports =
                        listOf(dll("a.dll", 3).replacing(ids[0]), dll("b.dll", 4).replacing(ids[1]))
                )
            DiskFaults.beforeMove = { target ->
                if (target == plugins.resolve(ids[1])) {
                    running = true
                    error("Game started")
                }
            }
            try {
                val error =
                    assertFailsWith<AgentBatchError> {
                        agentBatch("test", batch, allProfiles = true) {}
                    }
                assertContains(error.message!!, "Could not restore")
            } finally {
                DiskFaults.beforeMove = {}
                running = false
            }
            assertTrue(state.value.deferredModChange)
            assertTrue(ids[1] in io.gameFolder.applyProblems!!.value)
            assertEquals(before, state.value.installed)
            assertFailsWith<AgentBatchError> { agentBatch("test", batch, allProfiles = true) {} }
            retryApply()
            awaitDiskIdle()
            assertFalse(state.value.deferredModChange)
            assertEquals(old[0].sha256, digest(plugins.resolve(ids[0]).resolve("a.dll")))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun autosaveReadsThePublishedStateAfterAnAgentSave() = runTest {
        val gate = CompletableDeferred<Unit>()
        val writes = mutableListOf<Set<String>>()
        val saves =
            object : StatePersistence {
                override suspend fun load(): AppState? = null

                override suspend fun save(state: AppState) {
                    writes += state.installed.keys
                    gate.await()
                }
            }
        val store =
            AppStore(
                AppState(game = GameInfo("sandbox")),
                Demo.io().copy(persistence = saves),
                backgroundScope,
            )
        val before = store.state.value
        val mod = InstalledMod("m", versions = setOf("1"), defaultVersion = "1")
        val next = before.copy(installed = mapOf(mod.id to mod))
        val commit = async { store.commitAgentBatch(before, next, setOf(mod.id), {}) {} }
        advanceTimeBy(500) // The old state's autosave is due while the batch save is blocked.
        assertEquals(listOf(setOf("m")), writes)
        gate.complete(Unit)
        commit.await()
        runCurrent()
        assertEquals(listOf(setOf("m"), setOf("m")), writes)
        store.close()
    }

    @Test
    fun sameFilenameDifferentBuildsAreSeparateAndSwitchingDoesNotUninstall() = fixture {
        val first = dll("sample.dll", 1)
        val second = home.resolve("new").createDirectory().resolve(first.name)
        Files.move(first, second)
        dll("sample.dll", 2)
        val ids =
            agentBatch(
                "test",
                AgentBatch(imports = listOf(first.request(), second.request(false))),
            ) {}
        assertEquals(2, ids.distinct().size)
        val grant = Grant(null, setOf(Permission.SWITCH, Permission.UNINSTALL), Long.MAX_VALUE)
        suspend fun switchTo(id: String) {
            dispatch(this, grant, "switch", buildJsonObject { put("profile", id) }) {}
        }
        switchTo("default")
        assertEquals("default", state.value.profileId)
        assertFalse(plugins.resolve(ids.first()).exists())
        assertEquals(2, state.value.installed.size)
        switchTo("test")
        assertEquals(digest(first), digest(plugins.resolve(ids.first()).resolve(first.name)))
        dispatch(this, grant, "uninstall", buildJsonObject { put("id", ids.first()) }) {}
        assertFalse(plugins.resolve(ids.first()).exists())
        assertFalse(ids.first() in state.value.installed)
        assertFalse(state.value.deferredModChange)
        setSetting("showProfiles", JsonPrimitive(false))
        assertFailsWith<AgentError> { switchTo("test") }
    }

    @Test
    fun launchAndStopAreBoundToTheGameAndNeverQueuedForAnotherProfile() = fixture {
        val grant = Grant("test", setOf(Permission.LAUNCH, Permission.STOP), Long.MAX_VALUE)
        val args = buildJsonObject { put("profile", "test") }
        val original = state.value
        renameProfile("test", "Renamed")
        assertFailsWith<AgentBatchError> { agentLaunch(original) {} }
        assertFalse(io.launcher.running.value)
        dispatch(this, grant, "launch", args) {}
        assertTrue(io.launcher.running.value)
        kotlinx.coroutines.withTimeout(5000) {
            while (!state.value.gameRunning) kotlinx.coroutines.delay(10)
        }
        // A launcher without confirmed profile attribution needs all-profile permission.
        assertFailsWith<AgentError> { dispatch(this, grant, "stop-game", args) {} }
        assertTrue(io.launcher.running.value)
        dispatch(this, grant.copy(profileId = null), "stop-game", args) {}
        assertFalse(io.launcher.running.value)
    }

    @Test
    fun swapsLocalBuildsAndPersistsOnlyTheAuthorizedSwitches() = fixture {
        val old = dll("old.dll")
        val oldId = agentBatch("test", AgentBatch(imports = listOf(old.request()))) {}.single()
        val other = newProfile("Other", copyCurrent = true, activate = false)
        val empty = newProfile("Empty", copyCurrent = false, activate = false)
        assertEquals("test", state.value.profileId)
        val original = gamePlan(state.value, other).versions
        assertTrue(oldId in original)
        val first = dll("first.dll", 1)
        val second = dll("second.dll", 2)
        val installed =
            agentBatch(
                "test",
                AgentBatch(
                    imports = listOf(first.request(), second.request(false)),
                    disable = listOf(oldId),
                ),
            ) {}
        val saved = assertNotNull(persistence.load())
        assertEquals(original, gamePlan(saved, other).versions)
        assertTrue(gamePlan(saved, "default").versions.isEmpty())
        assertTrue(gamePlan(saved, empty).versions.isEmpty())
        assertEquals(setOf(installed.first()), gamePlan(saved).versions.keys)
        assertFalse(plugins.resolve(oldId).exists())
        assertEquals(digest(first), digest(plugins.resolve(installed.first()).resolve(first.name)))
        assertFalse(plugins.resolve(installed.last()).exists())
    }

    @Test
    fun preflightRejectsBadHashWrongProfileAndConflictingSwitches() = fixture {
        val good = dll("good.dll").request()
        val wrong = dll("other.dll", 1).request().copy(sha256 = good.sha256)
        assertFailsWith<AgentBatchError> {
            agentBatch("test", AgentBatch(imports = listOf(good, wrong))) {}
        }
        assertFailsWith<AgentBatchError> {
            agentBatch("default", AgentBatch(imports = listOf(good))) {}
        }
        assertFailsWith<AgentBatchError> {
            agentBatch("test", AgentBatch(enable = listOf("x"), disable = listOf("x"))) {}
        }
        assertTrue(state.value.installed.isEmpty())
        assertFalse(plugins.exists())
    }

    @Test
    fun revokedDuringPreparationLeavesNoProfileChangeAndRetryIsSafe() = fixture {
        val input = dll("test.dll")
        val hash = digest(input)
        val id = localModId(input, hash)
        val batch = AgentBatch(imports = listOf(input.request()))
        assertFailsWith<IllegalStateException> {
            agentBatch("test", batch) {
                check(!payloads.version(id, hash.take(12)).isDirectory()) { "Access ended." }
            }
        }
        assertTrue(state.value.installed.isEmpty())
        assertFalse(plugins.resolve(id).exists())
        assertEquals(listOf(id), agentBatch("test", batch) {})
    }

    @Test
    fun refusesStartingGameAndNeverDefersOrInstallsLoader() = fixture {
        val batch = AgentBatch(imports = listOf(dll("test.dll").request()))
        assertFailsWith<AgentBatchError> {
            checkAgentReady(state.value.copy(gameStarting = true), "test")
        }
        assertFailsWith<AgentBatchError> {
            checkAgentReady(state.value.copy(gameRunning = true), "test")
        }
        val loader = game.resolve("BepInEx/core/BepInEx.dll")
        loader.deleteExisting()
        assertFailsWith<AgentBatchError> { agentBatch("test", batch) {} }
        assertFalse(loader.exists())
        assertTrue(state.value.installed.isEmpty())
        assertFalse(state.value.deferredModChange)
    }

    @Test
    fun downloadingDoesNotChangeVersionsOrEnableMods() {
        val files = mapOf("1" to dll("one.dll", 1), "2" to dll("two.dll", 2))
        val mod =
            CatalogMod(
                "m",
                "M",
                versions = files.map { (version, file) -> ModVersion(version, hash = digest(file)) },
            )
        val downloader =
            object : Downloader {
                override suspend fun download(
                    mod: CatalogMod,
                    version: ModVersion,
                    progress: (Int) -> Unit,
                ) =
                    DownloadedFile(
                        files.getValue(version.version).toString(),
                        PayloadOrigin.REGISTRY_DOWNLOAD,
                        version.hash,
                    )
            }
        fixture(listOf(mod), downloader) {
            val one = AgentVersion("m", "1")
            val two = AgentVersion("m", "2")
            agentBatch("test", AgentBatch(installs = listOf(one))) {}
            assertTrue(gamePlan(state.value).versions.isEmpty())
            agentBatch("test", AgentBatch(enable = listOf("m"))) {}
            val other = newProfile("Other", copyCurrent = true, activate = false)
            agentBatch("test", AgentBatch(installs = listOf(two))) {}
            assertEquals("1", gamePlan(state.value).versions["m"])
            agentBatch("test", AgentBatch(versions = listOf(two))) {}
            assertEquals("1", gamePlan(state.value, other).versions["m"])
            assertEquals("2", gamePlan(state.value).versions["m"])
            assertEquals(digest(files.getValue("2")), digest(plugins.resolve("m/two.dll")))
        }
    }

    @Test
    fun preservesInterveningUiChanges() {
        val file = dll("sample.dll")
        val mod = CatalogMod("m", "M", versions = listOf(ModVersion("1", hash = digest(file))))
        lateinit var ui: AppStore
        val downloader =
            object : Downloader {
                override suspend fun download(
                    mod: CatalogMod,
                    version: ModVersion,
                    progress: (Int) -> Unit,
                ): DownloadedFile {
                    ui.renameProfile("test", "Changed while downloading")
                    return DownloadedFile(
                        file.toString(),
                        PayloadOrigin.REGISTRY_DOWNLOAD,
                        version.hash,
                    )
                }
            }
        fixture(listOf(mod), downloader) {
            ui = this
            val batch = AgentBatch(installs = listOf(AgentVersion("m", "1")), enable = listOf("m"))
            assertFailsWith<AgentBatchError> { agentBatch("test", batch) {} }
            assertEquals("Changed while downloading", state.value.profile().name)
            assertTrue(state.value.installed.isEmpty())
        }
    }

    @Test
    fun cannotReportSuccessForAnAlteredDeployment() = fixture {
        val file = dll("test.dll")
        val id = agentBatch("test", AgentBatch(imports = listOf(file.request()))) {}.single()
        plugins.resolve(id).resolve(file.name).writeText("modified")
        assertFailsWith<AgentBatchError> { agentBatch("test", AgentBatch(enable = listOf(id))) {} }
        assertEquals("modified", plugins.resolve(id).resolve(file.name).readText())
    }
}
