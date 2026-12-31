package nomad.core.store

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import nomad.core.io.*
import nomad.core.io.real.*
import nomad.core.model.*
import nomad.core.rules.hasProblem
import nomad.core.rules.isOn
import nomad.core.rules.packManaged

/** Only these fixed diagnostics may be forwarded to the command-line client. */
internal class AgentBatchError(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

internal inline fun batchCheck(valid: Boolean, message: () -> String) {
    if (!valid) throw AgentBatchError(message())
}

private inline fun <T : Any> batchValue(value: T?, message: () -> String): T =
    value ?: throw AgentBatchError(message())

@Serializable
data class AgentFile(
    val path: String,
    val sha256: String,
    val on: Boolean? = null,
    val replace: String? = null,
)

@Serializable data class AgentVersion(val id: String, val version: String)

@Serializable
data class AgentBatch(
    val imports: List<AgentFile> = emptyList(),
    val installs: List<AgentVersion> = emptyList(),
    val versions: List<AgentVersion> = emptyList(),
    val enable: List<String> = emptyList(),
    val disable: List<String> = emptyList(),
)

internal fun AppStore.checkAgentReady(s: AppState, profileId: String) {
    batchCheck(s.profileId == profileId && s.profiles.any { it.id == profileId }) {
        "The requested profile is not active."
    }
    batchCheck(!s.gameRunning && !s.gameStarting && !io.launcher.running.value) {
        "The game is running or starting."
    }
    batchCheck(
        s.firstStart.complete &&
            !s.game.folderMissing &&
            s.game.folder != null &&
            !s.gameIoPending &&
            s.localChanges.isEmpty() &&
            !s.deferredModChange &&
            s.trouble == null &&
            s.applyProblems.isEmpty() &&
            s.placementConflicts.isEmpty() &&
            s.downloads.none { it.status == DownloadStatus.ACTIVE }
    ) {
        "Finish pending operations and resolve any problems in NOMAD first."
    }
}

// Loading sizes and release dates does not change an installation plan.
internal fun AppState.sameAgentInputs(before: AppState): Boolean =
    profiles == before.profiles &&
        installed == before.installed &&
        settings == before.settings &&
        game == before.game &&
        catalog.size == before.catalog.size &&
        catalog.indices.all { i ->
            val old = before.catalog[i]
            val now = catalog[i]
            old === now ||
                (old.id == now.id &&
                    old.versions.size == now.versions.size &&
                    old.versions.indices.all { j ->
                        val v = old.versions[j]
                        now.versions[j].copy(sizeKb = v.sizeKb, dateMillis = v.dateMillis) == v
                    })
        }

private val sha256Pattern = Regex("[0-9a-f]{64}")

/**
 * Snapshot bytes before checking the digest. The caller cannot swap the source after validation.
 */
private fun AgentFile.stage(directory: Path): DownloadedFile {
    val input = Path.of(path)
    batchCheck(
        input.isAbsolute &&
            !path.startsWith("\\\\") &&
            !path.startsWith("//") &&
            input.extension.equals("dll", true) &&
            input.isRegularFile() &&
            !isLink(input)
    ) {
        "Choose an absolute local DLL path."
    }
    val expected = sha256.lowercase()
    batchCheck(expected.matches(sha256Pattern)) { "Supply a SHA-256 digest." }
    val file = safe(Files.createTempDirectory(directory, "build-"), input.name)
    Files.copy(input, file)
    batchCheck(digest(file) == expected) { "A DLL does not match the supplied SHA-256 digest." }
    batchCheck(Files.newInputStream(file).use { it.read() == 77 && it.read() == 90 }) {
        "Only DLLs can be imported."
    }
    return DownloadedFile(file.toString(), PayloadOrigin.LOCAL_FILE, expected)
}

private suspend fun ModStore.addAgentFile(
    key: AgentVersion,
    file: DownloadedFile,
    created: MutableList<AgentVersion>,
) {
    val (id, version) = key
    if (this is RealModStore && hasVersion(id, version)) {
        batchCheck(matchesAgentPayload(id, version, file)) { "A stored version would be replaced." }
    } else {
        put(id, version, file)
        if (file.origin == PayloadOrigin.LOCAL_FILE) created += key
        if (this is RealModStore)
            batchCheck(matchesAgentPayload(id, version, file)) {
                "The stored mod did not pass verification."
            }
    }
}

/** Cleanup is optional. A failed cleanup must not change the result of a committed batch. */
private suspend fun AppStore.cleanAgentBuilds(store: RealModStore, retired: List<AgentVersion>) {
    try {
        pendingAgentCleanup += retired
        if (
            pendingAgentCleanup.isEmpty() ||
                io.gameFolder.recoveryPending ||
                state.value.deferredModChange
        )
            return
        pendingAgentCleanup.removeAll {
            it.version in state.value.installed[it.id]?.versions.orEmpty()
        }
        (io.persistence as? RealPersistence)?.prepareAgentCleanup(
            pendingAgentCleanup.groupBy({ it.id }, { it.version })
        )
        for (key in pendingAgentCleanup.toList()) {
            runCatching { store.discardAgentBuild(key.id, key.version) }
                .onSuccess { pendingAgentCleanup.remove(key) }
                .onFailure { io.logger.error("clean up agent build", it) }
        }
    } catch (e: Exception) {
        io.logger.error("prepare agent cleanup", e)
    }
}

/**
 * Local replacements are Library-wide. Other edits only select versions and switches in the active
 * profile. A registry install makes an artifact available, selecting it only if the mod is new. No
 * implicit dependency changes.
 */
internal suspend fun AppStore.agentBatch(
    profileId: String,
    batch: AgentBatch,
    allProfiles: Boolean = false,
    checkAccess: () -> Unit,
): List<String> =
    withContext(Dispatchers.IO) {
        checkAccess()
        val before = state.value
        checkAgentReady(before, profileId)
        batchCheck(batch != AgentBatch()) { "Supply at least one mod change." }
        val installed = before.installed.toMutableMap()
        val local = mutableListOf<CatalogMod>()
        val replacements = mutableMapOf<String, LocalReplacement>()
        val store = io.modStore as? RealModStore
        val created = mutableListOf<AgentVersion>()
        val obsolete = mutableListOf<AgentVersion>()
        val imported = mutableListOf<String>()
        val transfers = mutableMapOf<AgentVersion, DownloadedFile>()
        val staging =
            if (batch.imports.isEmpty()) null else Files.createTempDirectory("nomad-import-")
        try {
            for (request in batch.imports) {
                checkAccess()
                val file = request.stage(checkNotNull(staging))
                val path = Path.of(file.path)
                val hash = checkNotNull(file.verifiedHash)
                val id = request.replace ?: localModId(path, hash)
                imported += id
                if (request.replace != null) {
                    val current = batchValue(before.installed[id]) { "Unknown replacement mod ID." }
                    batchCheck(current.source == ModSource.LOCAL) {
                        "Cannot replace a registry mod with a local file."
                    }
                    batchCheck(before.profiles.none { packManaged(before, id, it.id) }) {
                        "Cannot replace a mod managed by a pack."
                    }
                    batchCheck(
                        allProfiles ||
                            before.profiles.none { it.id != profileId && isOn(before, id, it.id) }
                    ) {
                        "Another profile uses this mod. Ask the player for All profiles access. Do not import it as a new mod."
                    }
                    batchCheck(id !in replacements) { "Replace each mod ID only once." }
                    batchCheck(request.on == null) {
                        "Use enable or disable with a replacement, not on."
                    }
                    batchCheck(batch.versions.none { it.id == id }) {
                        "Do not select a version for a mod being replaced."
                    }
                    val previous =
                        current.profiles.values.map { it.version }.toSet() + current.defaultVersion
                    val retire = store?.obsoleteAgentBuilds(id, previous).orEmpty()
                    obsolete += retire.map { AgentVersion(id, it) }
                    val replacement = LocalReplacement(path.name, retire)
                    replacements[id] = replacement
                    installed[id] = replacement.update(current)
                    transfers[AgentVersion(id, replacement.version)] = file
                    continue
                }
                val version = hash.take(12)
                batchCheck(id !in installed && before.catalog.none { it.id == id }) {
                    "This local build already exists. Use its installed ID."
                }
                transfers[AgentVersion(id, version)] = file
                local +=
                    CatalogMod(
                        id,
                        path.nameWithoutExtension,
                        versions = listOf(ModVersion(version)),
                        localFile = path.name,
                    )
                installed[id] =
                    InstalledMod(
                        id,
                        ModSource.LOCAL,
                        path.name,
                        setOf(version),
                        version,
                        mapOf(profileId to ProfileMod(request.on == true, version)),
                    )
            }
            val registry =
                batch.installs.associateWith { key ->
                    val (id, version) = key
                    val mod = before.mod(id)
                    val artifact =
                        batchValue(mod.versions.singleOrNull { it.version == version }) {
                            "Unknown registry version."
                        }
                    batchCheck(
                        mod.localFile == null &&
                            artifact.unavailableReason == null &&
                            normalizedHash(artifact.hash)?.matches(sha256Pattern) == true
                    ) {
                        "Choose a registry version with a SHA-256 digest."
                    }
                    val old = installed[id]
                    batchCheck(
                        old == null ||
                            (old.source == ModSource.REGISTRY &&
                                !old.fileMissing &&
                                version !in old.versions)
                    ) {
                        "This version is already installed or conflicts with a local mod."
                    }
                    installed[id] =
                        old?.copy(versions = old.versions + version)
                            ?: InstalledMod(
                                id,
                                versions = setOf(version),
                                defaultVersion = version,
                                profiles = mapOf(profileId to ProfileMod(false, version)),
                            )
                    mod to artifact
                }
            val switches = batch.enable + batch.disable
            val versions = batch.versions.associate { it.id to it.version }
            batchCheck(
                switches.distinct().size == switches.size && versions.size == batch.versions.size
            ) {
                "Select each switch and version only once."
            }
            val changed = switches.toSet() + versions.keys
            for (id in changed) {
                batchCheck(local.none { it.id == id }) { "Use on in the import entry." }
                val mod = batchValue(installed[id]) { "Unknown mod." }
                val current = mod.profiles[profileId] ?: ProfileMod(false, mod.defaultVersion)
                val version = versions[id] ?: current.version
                batchCheck(!mod.fileMissing && version in mod.versions) {
                    "The requested version is missing."
                }
                val on = if (id in switches) id in batch.enable else current.on
                installed[id] =
                    mod.copy(
                        profiles =
                            mod.profiles + (profileId to current.copy(on = on, version = version))
                    )
            }
            val catalog = before.catalog.map { replacements[it.id]?.update(it) ?: it }
            val next = before.copy(installed = installed, catalog = catalog + local)
            val active = gamePlan(next).versions
            batchCheck(active.keys.none { hasProblem(next, it) }) {
                "Check for missing dependencies, files or conflicting mods."
            }
            for ((key, pair) in registry) {
                checkAccess()
                val (mod, artifact) = pair
                val file = io.downloader.download(mod, artifact) {}
                transfers[key] = file
                batchCheck(
                    file.origin == PayloadOrigin.REGISTRY_DOWNLOAD &&
                        file.verifiedHash == normalizedHash(artifact.hash) &&
                        digest(Path.of(file.path)) == file.verifiedHash
                ) {
                    "A registry download failed verification."
                }
            }
            commitAgentBatch(
                before,
                next,
                changed + imported,
                checkAccess,
                cleanup = { committed ->
                    val retired = if (committed) obsolete else created
                    if (store != null) cleanAgentBuilds(store, retired)
                },
            ) {
                for ((id, version) in active + versions) {
                    if (AgentVersion(id, version) !in transfers)
                        batchCheck(io.modStore.hasVersion(id, version)) {
                            "A required version is missing."
                        }
                }
                if (store != null) {
                    for ((id, replacement) in replacements) {
                        val current = before.installed.getValue(id)
                        val file = transfers.getValue(AgentVersion(id, replacement.version))
                        val selected =
                            current.profiles.values.map { it.version }.toSet() +
                                current.defaultVersion
                        val identical =
                            !current.fileMissing &&
                                selected.all { version ->
                                    store.hasVersion(id, version) &&
                                        store.hashes(id, version).values.singleOrNull() ==
                                            file.verifiedHash
                                }
                        batchCheck(!identical) { "The DLL is identical to the current file." }
                    }
                }
                for ((key, file) in transfers) {
                    checkAccess()
                    io.modStore.addAgentFile(key, file, created)
                }
            }
            imported
        } finally {
            transfers.values.forEach { it.close() }
            staging?.let(::deleteTree)
        }
    }
