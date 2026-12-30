# NOMAD on Linux

The planned 0.2.0 release supports the native Linux game and the Windows game under Proton. Linux support is in beta. You will not need to enable **Get test versions of NOMAD** for 0.2.0.

## Find your game folder

In your Steam Library, right-click **Nuclear Option** and select **Manage > Browse local files**. Look for `NuclearOption.x86_64` for native Linux or `NuclearOption.exe` for Proton.

NOMAD checks the saved folder first, then searches standard Steam, Flatpak Steam and Snap Steam locations and the libraries listed in `libraryfolders.vdf`. If both executables are present, NOMAD uses the newer file. On Linux it prefers the native game if the dates match. Check that the detected build matches the one Steam starts.

To change the folder later, use **Settings > Game > Game folder > Choose folder**. A common location is `~/.local/share/Steam/steamapps/common/Nuclear Option`.

## Steam launch options

With the game closed, turn on a mod in NOMAD. If the mod loader is missing, NOMAD installs BepInEx. Wait for installation to finish before changing Steam's launch options.

In Steam, right-click **Nuclear Option** and open **Properties > General > Launch Options**. Save a copy of any existing options. Enter **one** of the lines below in Steam, not in NOMAD's **Start options**. Each line assumes an empty field. Include `%command%` exactly once.

### Proton

Check that the Windows version of BepInEx is installed and that `winhttp.dll` is next to `NuclearOption.exe`. Use:

```text
WINEDLLOVERRIDES="winhttp.dll=n,b" %command%
```

### Native Linux (planned 0.2.0)

Use this only after installing the Linux version of BepInEx. Check that `run_bepinex.sh` is next to `NuclearOption.x86_64` and has permission to run as a program. **Steam cannot start the game through a missing or non-executable script.**

```text
./run_bepinex.sh %command%
```

## Remove the loader or recover a failed launch

- **Steam will not start the game:** Restore your previous launch options, or clear the field if it was empty. Try starting Nuclear Option directly from Steam. If that works, check the game build and loader files above before adding the matching option again.
- **The game starts without mods:** Check the active profile in **Library**. For a damaged BepInEx 5.4.23.4 installation, use **Settings > Game > Mod loader > Repair**. For another version, use its original installer. See [Troubleshooting](troubleshooting.md) for other causes.
- **You want one session without mods:** Use **Play without mods** in the **Play** menu if NOMAD detects the running game. If it does not, as can happen with [Flatpak](#flatpak-limitations), temporarily restore your Steam launch options from before BepInEx and start the game from Steam.
- **You want to remove all mods:** Close the game and back up any mods you cannot download again. **Settings > Danger zone > Remove all mods** clears the Library and removes mods from all profiles. It keeps stored copies. Only unchanged loader files recorded as NOMAD's own in the current settings folder are eligible for removal. Check the result. Restore your original Steam launch options, keeping unrelated arguments. Remove the Proton override if you added it for BepInEx. On native Linux, remove `./run_bepinex.sh %command%` if the script is gone.

## Flatpak limitations

The NOMAD Flatpak has access to your home folder, Steam's data folder and the Flatpak Steam folder at `~/.var/app/com.valvesoftware.Steam`. A library on another drive may need separate read and write permission for NOMAD. If the folder is missing or not writable, grant access to that library or use a non-Flatpak build of NOMAD.

The sandbox can prevent NOMAD from seeing the running game. Close Nuclear Option yourself before changing mods. If NOMAD cannot detect the game, do not rely on **Play without mods** to keep the loader off for the whole session.

[Back to the user guide](user-guide.md)
