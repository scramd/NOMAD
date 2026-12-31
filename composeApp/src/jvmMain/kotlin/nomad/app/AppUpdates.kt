package nomad.app

import dev.nucleusframework.updater.NucleusUpdater
import dev.nucleusframework.updater.UpdateResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import nomad.core.model.SettingsValues

/** Optional updater work never blocks startup or mod management. */
class AppUpdates(private val create: (Boolean) -> NucleusUpdater = ::createUpdater) {
    suspend fun check(
        settings: SettingsValues?,
        manual: Boolean = false,
        status: (String) -> Unit,
        beforeInstall: suspend () -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        // The first composition can run before the settings have loaded.
        if (settings == null) return@withContext
        val mode = settings.general["appUpdate"]?.content ?: "Tell me"
        if (mode == "Never" && !manual) return@withContext
        runCatching {
                val updater = create(settings.general["channel"]?.content == "true")
                if (!updater.isUpdateSupported()) {
                    if (manual) status("This build cannot check for updates. Open the releases page to get NOMAD.")
                    return@runCatching
                }
                when (val result = updater.checkForUpdates()) {
                    is UpdateResult.Available -> {
                        if (manual || mode != "By itself" || requiresManualUpdate()) {
                            status(
                                "A NOMAD update is available. Download it from the Releases page in About and updates."
                            )
                        } else {
                            var file: File? = null
                            updater.downloadUpdate(result.info).collect { progress ->
                                file = progress.file ?: file
                            }
                            file?.let { beforeInstall(); updater.installAndRestart(it) }
                        }
                    }
                    is UpdateResult.NotAvailable ->
                        if (manual) status("You have the newest version of NOMAD.")
                    is UpdateResult.Error -> if (manual) status("Could not check for NOMAD updates.")
                }
            }
            .onFailure { if (manual) status("Could not check for NOMAD updates.") }
    }
}
