package nomad.core.store

import java.util.UUID
import nomad.core.model.*

/** A separate payload keeps the previous file available for Undo. Switches and pins stay put. */
internal class LocalReplacement(
    private val filename: String,
    private val retire: Set<String> = emptySet(),
) {
    val version = "local-" + UUID.randomUUID()

    fun update(mod: CatalogMod) =
        mod.copy(
            localFile = filename,
            versions = mod.versions.filterNot { it.version in retire } + ModVersion(version),
        )

    fun update(mod: InstalledMod) =
        mod.copy(
            fileName = filename,
            versions = (mod.versions - retire) + version,
            defaultVersion = version,
            profiles = mod.profiles.mapValues { (_, pm) -> pm.copy(version = version) },
            fileMissing = false,
        )
}
