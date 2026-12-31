package nomad.ui

import dev.nucleusframework.core.runtime.ExecutableType
import dev.nucleusframework.core.runtime.Platform as RuntimePlatform
import kotlin.test.*
import kotlinx.serialization.json.JsonPrimitive
import nomad.app.*
import nomad.core.model.SettingsValues

class AcceptancePreferencesTest {
    @Test fun launchChoicesInvokeOnlyTheirEffect() {
        var minimised = 0
        var closed = 0
        gameStartedAction("Keep NOMAD open", { minimised++ }, { closed++ })
        assertEquals(0, minimised + closed)
        gameStartedAction("Minimise NOMAD", { minimised++ }, { closed++ })
        assertEquals(1, minimised)
        assertEquals(0, closed)
        gameStartedAction("Close NOMAD", { minimised++ }, { closed++ })
        assertEquals(1, minimised)
        assertEquals(1, closed)
    }
    @Test fun startupChoicesSelectTheSavedOrExplicitPage() {
        fun settings(choice: String, last: String = "Settings") =
            SettingsValues(mapOf("startPage" to JsonPrimitive(choice), "lastPage" to JsonPrimitive(last)))
        assertEquals(Page.Settings, startupPage(settings("The page I used last")))
        assertEquals(Page.Browse, startupPage(settings("Browse")))
        assertEquals(Page.Library, startupPage(settings("Library")))
        assertEquals(Page.Browse, startupPage(settings("The page I used last", last = "A page of another version")))
        assertEquals(Page.Browse, startupPage(SettingsValues()))
    }
    @Test fun manualUnsupportedCheckAnswersEvenWhenAutomaticChecksAreDisabled() = kotlinx.coroutines.runBlocking {
        val answers = mutableListOf<String>()
        val requested = mutableListOf<Boolean>()
        val updates = AppUpdates { beta -> requested.add(beta); createUpdater(beta) }
        val saved = SettingsValues(mapOf("appUpdate" to JsonPrimitive("Never"), "channel" to JsonPrimitive(true)))
        updates.check(null, status = answers::add)
        updates.check(saved, status = answers::add)
        assertTrue(requested.isEmpty(), "Do not start a check before loading settings or in Never mode")
        updates.check(saved, manual = true, status = answers::add)
        assertEquals(listOf(true), requested)
        assertEquals(1, answers.size)
        assertContains(answers.single(), "releases page")
        answers.clear()
        updates.check(SettingsValues(), status = answers::add)
        assertEquals(listOf(true, false), requested)
        assertTrue(answers.isEmpty(), "Unsupported startup checks must stay quiet")
    }
    @Test fun archivesAndPortableAppsRequireManualReplacement() {
        assertTrue(needsManualCheck(ExecutableType.PORTABLE))
        assertTrue(needsManualCheck(ExecutableType.FLATPAK))
        assertFalse(needsManualCheck(ExecutableType.ZIP))
        assertTrue(requiresManualUpdate(RuntimePlatform.Linux, ExecutableType.FLATPAK))
        assertTrue(requiresManualUpdate(RuntimePlatform.Windows, ExecutableType.ZIP))
        assertTrue(requiresManualUpdate(RuntimePlatform.Linux, ExecutableType.ZIP))
        assertTrue(requiresManualUpdate(RuntimePlatform.Windows, ExecutableType.PORTABLE))
        assertFalse(requiresManualUpdate(RuntimePlatform.Windows, ExecutableType.MSI))
        assertFalse(requiresManualUpdate(RuntimePlatform.Linux, ExecutableType.APPIMAGE))
    }
    @Test fun testChannelFindsPublishedBetaTagsFromAtom() {
        assertEquals("latest", updaterChannel(false))
        assertEquals("beta", updaterChannel(true))
        fun feed(vararg tags: String) = """<feed xmlns="http://www.w3.org/2005/Atom">${tags.joinToString("") { """<entry><link href="https://github.com/scramd/NOMAD/releases/tag/$it"/></entry>""" }}</feed>"""
        fun newest(vararg tags: String) = testReleaseTag(feed(*tags))?.tag
        assertEquals("v0.2.0-beta.2", newest("v0.2.0-beta.2", "v0.1.2"))
        // A normal release newer than the last test version reaches test-version players too.
        assertEquals("v0.2.0", newest("v0.2.0", "v0.2.0-beta.2", "v0.2.0-beta.1"))
        assertEquals("v0.3.0-beta.1", newest("v0.2.1", "v0.3.0-beta.1", "v0.2.0"))
        assertEquals("v0.2.0-beta.10", newest("v0.2.0-beta.9", "v0.2.0-beta.10"))
        assertNull(newest("v0.4-alpha", "5.6.0", "v0.3.0-alpha.1"))
        assertNull(testReleaseTag(feed()))
        assertNull(testReleaseTag(feed("v0.1.2-beta.1").replace("scramd/NOMAD", "scramd/NNOMM")))
        assertNull(testReleaseTag("""<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>v0.2.0-beta.1</title><link href="https://example.com/releases/tag/v0.2.0-beta.1"/></entry></feed>"""))
        assertEquals(null, testReleaseTag(feed("v0.2.0"))?.beta)
        assertEquals(2, testReleaseTag(feed("v0.2.0-beta.2"))?.beta)
    }
    @Test fun updateDownloadsUseTheReleaseTag() {
        // The update files say "0.2.0-beta.1"; the release's tag is "v0.2.0-beta.1".
        assertEquals(
            "https://github.com/scramd/NOMAD/releases/download/v0.2.0-beta.1/nomad-0.2.0-beta.1-win-x64.msi",
            releaseDownloadUrl("nomad-0.2.0-beta.1-win-x64.msi", "0.2.0-beta.1"),
        )
    }
}
