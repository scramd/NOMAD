# NOMAD architecture

This file says how the Kotlin app is built. `AGENTS.md` has the fixed decisions, `design/DESIGN.md` says what to build, the mock in `design/mock/` is the agreed look and behaviour. Where this file is silent, follow the mock.

## Modules and packages

| Gradle module | Kind | Packages | Contents |
| --- | --- | --- | --- |
| `:core` | Kotlin/JVM library, **no Compose dependency** | `nomad.core.*` | Domain model, the store and its actions, all rules (filters, search, problems, updates, versions per profile, pack diffs, broken-mod test), settings, downloads, disk and network work. |
| `:composeApp` | Compose Desktop app | `nomad.app` (start, window, platform work), `nomad.ui.*` | Theme, component kit, shell, screens, dialogs, render harness. |

`:composeApp` depends on `:core`. `:core` must never depend on Compose, so a Compose import there fails the build. File dialogs, drag and drop, the window and opening folders or links stay in `:composeApp`.

Packages in `:core`:

- `nomad.core.model`: plain data: `CatalogMod`, `ModVersion`, `InstalledMod`, `Profile`, `Pack`, `Download`, `Toast`, `GameInfo` and so on.
- `nomad.core.rules`: pure functions over the state: Browse list and counts, tag counts, search with match reasons, Library list, quick-filter counts, problems, updates, pack import and pack update diffs, command-search ranking (`fuzzy`), formatting (`ago`, `size`, `num` exactly as in `design/mock/src/data.js`).
- `nomad.core.store`: `AppStore`: holds `StateFlow<AppState>` and has one function per player action (install, update, turn on/off, uninstall with Undo, profiles, packs, settings, broken-mod test, play). Actions return at once; slow work runs on `Dispatchers.IO` and updates the state when done.
- `nomad.core.settings`: live definitions from `settings.json`, values, per-profile overrides and saving. The [mock generator is out of date](../core/README.md#io-and-settings).
- `nomad.core.agent`: temporary access, grant checks, CLI and loopback transport. `nomad.core.store` prepares and applies agent batches to the same store as player actions.
- `nomad.core.io`: interfaces for everything that touches the disk, the network or the game (`Registry`, `MetaSource` for sizes and dates, `ReleaseNotesSource`, `Downloader`, `ModStore`, `GameFolder`, `GameLauncher`, `SettingsFile`, `Clock`), and their real implementations.
- `nomad.core.demo`: the invented data of the mock (`design/mock/src/data.js`) as a seed for the store, with fake IO (downloads that tick like the mock's) and a fixed clock. Used by tests, the render harness and the demo mode of the app.

Packages in `:composeApp`:

- `nomad.app`: `main`, the window (Nucleus decorated window, Tao backend, custom title bar), single instance, file associations, updater, platform helpers.
- `nomad.ui.theme`: colour tokens for dark and light (from `styles.css`), Archivo type styles (wide, normal, narrow with tabular numbers), sizes, motion (reduce motion turns it off).
- `nomad.ui.kit`: the component set on Compose foundation (no Material): buttons (primary, strong, upd, line, ghost, danger; sizes sm, normal, lg), icon button, switch, check box, radio, chip, filter option, segmented control, text field, select, menu, dialog with scrim, toast, badge, tag, progress bar, tooltip, mod icon tile, icons.
- `nomad.ui.shell`: title bar, sidebar, Play box, detail-panel host, toasts layer, overlay layer, narrow layout.
- `nomad.ui.browse`, `nomad.ui.library`, `nomad.ui.panel`, `nomad.ui.settings`, `nomad.ui.dialogs`, `nomad.ui.palette` (screens and overlays), `nomad.ui.shots` (render harness).
- `nomad.ui.UiState`: view state that is not domain state: page, open panel and its tab, overlay, menu, Browse query, Library query and selection, Settings view. Plain Kotlin with Compose snapshot state.

## State and threads

- One `AppStore` per app. The UI collects `store.state` and calls store actions. Nothing slow runs on the UI thread: network, hashing, copying, unpacking and directory scans run on `Dispatchers.IO`.
- Domain state (catalog, installed mods, profiles, settings, downloads, toasts, game running, connection state, broken-mod test) lives in `AppState` in `:core`. View state lives in `UiState` in `:composeApp`.
- Rules are pure functions in `nomad.core.rules`, tested without UI.
- Undo: an action that Undo can reverse puts a `Toast` with an Undo action into the state. Ctrl Z runs the newest Undo toast.

## Temporary agent access

`Main.kt` handles `agent` before UI startup and single-instance activation. The client connects to the running manager using its settings home. It does not open a second runtime. `AppModel` owns `AgentAccess`, exposes session status to Settings and the banner, and closes access on shutdown. See [permissions and commands](../docs/agent-access.md).

## Disk layout (real mode)

- Settings folder: `%APPDATA%\NOMAD` on Windows, `$XDG_CONFIG_HOME/NOMAD` (or `~/.config/NOMAD`) elsewhere. Override for tests and the sandbox: environment variable `NOMAD_HOME`. Never NOMM's folder.
- A temporary session uses an owner-only `.agent-session` file in the settings folder. It contains a credential. Never include it in diagnostics. See [session storage](../core/IO.md#temporary-agent-sessions).
- The mod store defaults to `<settings folder>/mods`. A player can move it. Each stored version is separate from the Library and profile records that refer to it.
- First start previews a folder. Confirmation copies existing mods into the store without changing the game folder. NOMAD records takeover in its private home.
- When applying a profile, NOMAD places enabled mods under `BepInEx/plugins`. It checks `.nnomm-state.json` there against private ownership records. Recovery works per entry. Changes deferred during play can apply on observed exit.
- Play can apply mods, install the loader and change the BepInEx console setting. Play without mods temporarily changes the loader configuration. See [file ownership and recovery](../core/IO.md).

## Modes

- **Real**: `RealRuntime.open()` loads settings, opens the store and starts real IO. On a fresh home, discovery can find Steam libraries on Windows and Linux.
- **Demo**: `--demo`, `--kit` or `NOMAD_DEMO=1` uses `demoStore()` and fake mod operations. The desktop window still reads and saves placement and pane widths in `window.properties`. Temporary agent access is unavailable.
- **Development**: follow the [sandbox setup](../docs/development.md#never-use-your-real-game-folder). `NOMAD_HOME` alone does not isolate Steam. Verify the selected folder before takeover. For Play or agent launches, also set `NOMAD_SANDBOX_LAUNCHER` to a runnable test executable before startup.

## Render harness

`tools/gradlew-locked :composeApp:renderShots` renders named states of the app (demo mode) to `composeApp/build/shots/<name>.png` without a window, with Compose's `ImageComposeScene`. A state is described by a `ShotSpec` (page, theme, size, view state, store actions). Names follow `design/mock/shots/` (for example `04-library`). Sizes: the window inside the mock pictures, 1328 x 792 for the wide pictures and 728 x 720 for the narrow ones. `tools/compare-shots` puts each render beside its mock picture in `composeApp/build/shots/compare/`.

## Builds on the development machine

On the shared Linux machine use `tools/gradlew-locked` (two build slots). On Windows use `.\gradlew.bat`.
