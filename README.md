# NOMAD

NOMAD (Nuclear Option Mod Archive & Deployment) lets you find, install and update mods for [Nuclear Option](https://store.steampowered.com/app/2168680/Nuclear_Option/). Keep a multiplayer profile for your squad and a separate one for trying new mods. Share either as a modpack.

## Download

NOMAD has no published build yet. [Build it from source](docs/development.md#build-and-run) or check [Releases](https://github.com/scramd/NOMAD/releases) for new builds.

NNOMM is retired. Both [NNOMM betas](https://github.com/scramd/NNOMM/releases) remain available but will not update to NOMAD. See [Switching from NNOMM](docs/user-guide.md#switching-from-nnomm) to bring over your profiles.

**Planned for 0.2.0: Windows stable, Linux beta.** One release will cover both platforms, including native Linux and Proton. Neither platform will need **Get test versions of NOMAD** enabled for 0.2.0.

## Start in four steps

1. Close Nuclear Option and open NOMAD. Check the game folder. If NOMAD cannot find it, select **Choose folder** and pick the folder Steam opens under **Manage > Browse local files**.
2. Select **Open my Library** to see existing mods, or **Look for mods first** to browse.
3. In **Browse**, select **Install** on a mod you trust. Mods can run code on your computer. NOMAD installs the BepInEx mod loader if needed.
4. In **Library**, turn on the mods you want in your current profile. On Linux, [set the Steam launch option](docs/linux.md#steam-launch-options). Select **Play** to start Nuclear Option through Steam.

![The Library shows which mods are on in the current profile. The Needs tab lists aircraft that use Blueprinter.](docs/images/library.png)

*The 0.2.0 development build with example mods. The Library is shared across profiles. Switches apply to one profile, but replacing a local file or uninstalling a mod affects them all.*

## Guides and help

- [User guide](docs/user-guide.md) — manage mods, switch profiles and share modpacks.
- [Linux setup](docs/linux.md) — select the game folder, set up BepInEx and recover from launch problems.
- [Troubleshooting](docs/troubleshooting.md) — check why a mod will not load or a download failed.
- [Temporary agent access](docs/agent-access.md) — give a local agent limited access through NOMAD.
- [Development](docs/development.md) — build and test NOMAD from source.

## Credits and licence

NOMAD started as [NNOMM](https://github.com/scramd/NNOMM), a fork of [NOMM](https://github.com/Combat787/NOMM) by Combat787. Use only one manager at a time for the same game folder.

[KopterBuzz’s NOMNOM registry](https://github.com/KopterBuzz/NOMNOM) supplies the mod list. The mods belong to their authors. The Archivo typeface uses the SIL Open Font License.

NOMAD and the code it uses from NOMM are available under the [MIT licence](LICENSE). NOMAD is not affiliated with the developers of Nuclear Option.
