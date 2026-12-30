package nomad.ui

import coil3.PlatformContext
import coil3.disk.DiskCache
import java.nio.file.Files
import kotlin.test.*
import nomad.app.IMAGE_DISK_CACHE_MAX_BYTES
import nomad.app.IMAGE_MEMORY_CACHE_MAX_BYTES
import nomad.app.buildImageLoader
import nomad.app.imageCacheDirectory

class ImageCacheTest {
    @Test
    fun picturesStayOnDiskAfterARestartAndBothCachesHaveALimit() {
        val dir = Files.createTempDirectory("nomad-coil-cache-")
        try {
            val cacheDir = dir.resolve("images")
            fun <T> withDiskCache(block: (DiskCache) -> T): T {
                val loader = buildImageLoader(PlatformContext.INSTANCE, cacheDir)
                val disk = assertNotNull(loader.diskCache)
                try {
                    assertEquals(IMAGE_MEMORY_CACHE_MAX_BYTES, assertNotNull(loader.memoryCache).maxSize)
                    assertEquals(IMAGE_DISK_CACHE_MAX_BYTES, disk.maxSize)
                    return block(disk)
                } finally {
                    disk.shutdown()
                    loader.shutdown()
                }
            }
            withDiskCache { disk ->
                val editor = assertNotNull(disk.openEditor("https://example.com/mod.png"))
                Files.writeString(editor.metadata.toNioPath(), "headers")
                Files.writeString(editor.data.toNioPath(), "picture")
                editor.commit()
            }
            val kept = withDiskCache { disk ->
                assertNotNull(disk.openSnapshot("https://example.com/mod.png")).use { saved ->
                    val file = saved.data.toNioPath().toAbsolutePath().normalize()
                    assertTrue(file.startsWith(cacheDir.toAbsolutePath().normalize()))
                    Files.readString(file)
                }
            }
            assertEquals("picture", kept)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun imageCacheDirectoryUsesLocalCacheLocations() {
        val homeOverride =
            imageCacheDirectory(
                env = mapOf("NOMAD_HOME" to "/tmp/nomad-custom"),
                os = "Linux",
                userHome = "/home/tester",
            )
        assertTrue(homeOverride.toString().replace('\\', '/').endsWith("/tmp/nomad-custom/cache/images"))

        val linuxXdg =
            imageCacheDirectory(
                env = mapOf("XDG_CACHE_HOME" to "/var/cache/tester"),
                os = "Linux",
                userHome = "/home/tester",
            )
        assertTrue(linuxXdg.toString().replace('\\', '/').endsWith("/var/cache/tester/NOMAD/images"))

        val linuxDefault =
            imageCacheDirectory(
                env = emptyMap(),
                os = "Linux",
                userHome = "/home/tester",
            )
        assertTrue(linuxDefault.toString().replace('\\', '/').endsWith("/home/tester/.cache/NOMAD/images"))

        val windowsLocal =
            imageCacheDirectory(
                env = mapOf("LOCALAPPDATA" to "C:/Users/tester/AppData/Local"),
                os = "Windows 11",
                userHome = "C:/Users/tester",
            )
        assertTrue(
            windowsLocal.toString().replace('\\', '/').endsWith("/AppData/Local/NOMAD/cache/images")
        )
    }
}
