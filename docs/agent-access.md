# Temporary agent access

Let a local agent use the open copy of NOMAD for a limited time. You choose the profiles and actions. The agent runs NOMAD's command line on the same computer, under your account. It does not need an MCP server or a second manager.

## Before you start

- **Any local program running as you can use the grant.** It is not tied to one chat or one agent. The permissions limit only NOMAD's interface, not file or shell access a program already has.
- **Every grant reveals** the names, IDs and active status of the profiles in scope. **Read profiles and installed mods** also reveals the entire shared Library, installed versions and game state, even for one profile. The switches and selected versions describe the requested profile.
- Mods can run code when the game starts. Only allow files and sources you trust. A matching hash checks the file, not its safety. Installing or importing adds to the shared Library. Replacing a local file changes it in every profile.
- **Stop game** can lose unsaved progress. With one profile, NOMAD must have observed the process during a normal launch with that profile. With **All profiles**, the agent can stop a single recognised game process even if it started outside NOMAD. After ten seconds NOMAD can force it to close.

For development, [isolate both the game folder and the launcher](development.md#never-use-your-real-game-folder) before granting access. A separate settings folder does not isolate Steam or limit which processes NOMAD can see.

## Give access

1. Finish first start. Open **Settings > Agent access**. If you are viewing settings for one profile, switch to **All profiles** first. That changes the settings view, not the grant. Access is unavailable in demo mode.
2. Choose **One profile** and select the profile, or choose **All profiles**. For mod changes, make the intended profile active first.
3. Select only the permissions the task needs. Presets change the checkboxes, not the scope. **Read only** includes reading settings. **Test local mods** allows inspection, local DLL imports and replacements, switches and version changes, but not registry installs, uninstall or game controls.
4. Choose a duration (custom: 1 to 1440 minutes). Select **Start temporary access**. The banner shows the scope and time left. **Permissions** returns here.
5. Select **Copy agent instructions**. Review the text before pasting it into a trusted agent chat. It includes the launcher path and expiry, not the session credential. A development build can include the Java classpath. Give the agent its task separately and leave NOMAD open.

The agent must use the same settings folder as the running manager. If you set `NOMAD_HOME`, set it to the same path in the agent's environment. The copied commands do not set it. **Never send the `.agent-session` file** or paste its contents into a chat.

Select **Stop access** to revoke access or change the grant. Expiry, closing NOMAD or removing the only authorised profile also ends access. This does not undo changes or stop the game. A deployment already in progress can finish. **Recent activity** keeps up to 30 request summaries in memory after you stop access.

## Commands

Use the launcher from the copied instructions. Start with `agent help --json` for the commands and examples allowed now, then `agent status --json` for the scope, permissions, expiry and profile IDs. Use IDs, not display names. For arguments, send one UTF-8 JSON object to `agent <command> --json --stdin`. Without `--stdin`, NOMAD uses `{}`.

For example, with read permission, replace `PROFILE_ID` with an ID from `status` and use the actual path to NOMAD:

```powershell
'{"profile":"PROFILE_ID"}' | & 'C:\path\to\NOMAD.exe' agent inspect --json --stdin | Out-String
```

```sh
printf '%s\n' '{"profile":"PROFILE_ID"}' | /path/to/NOMAD agent inspect --json --stdin
```

In a one-profile session, you can omit `profile`. With **All profiles**, supply it for profile actions. For `settings` and `set`, omitting it with **All profiles** targets general settings.

| Command | Permission and effect |
| --- | --- |
| `help`, `status` | Available in every active session. |
| `inspect`, `catalog` | Read profiles and installed mods. Inspect the Library and game state, or search registry names and IDs with `query` to find versions and dependencies. |
| `batch` | Active profile only. Each field needs its own permission. See below. |
| `switch` | Switch active profile. Can apply the target profile to the game folder. Show profiles in NOMAD before switching away from Default. |
| `create`, `rename`, `delete` | Separate permissions. Create requires **All profiles** and makes an empty, inactive profile. Delete works only on inactive profiles other than Default. |
| `uninstall` | Uninstall mods globally. Requires **All profiles**. Removes the mod from the Library and every profile. |
| `settings`, `set` | Read or change settings, separately. Only listed toggles and selections, not paths, launch arguments or update policies. Use the keys, scopes and values in `help` for `set`. |
| `launch`, `stop-game` | Separate permissions. Both require the active profile. A successful launch request does not prove the game started. If the profile closes NOMAD on launch, access ends too. |

### Change mods together

Use one `batch` request for related changes. For example, with permission to change versions and switches, select an installed version and turn it on:

```json
{
  "profile": "PROFILE_ID",
  "versions": [{"id": "MOD_ID", "version": "EXACT_VERSION"}],
  "enable": ["MOD_ID"]
}
```

- `installs` takes `id` and `version` pairs. NOMAD checks each download against the registry’s SHA-256 hash. New mods start off. Adding a version to an existing mod does not select it. Use `versions` to select an installed or newly requested version.
- `enable` and `disable` take mod IDs. Include needed dependencies and their switches explicitly. NOMAD checks the resulting set for missing dependencies, files and conflicts. Agent operations do not install the loader. Before deploying or launching with enabled mods, install or repair the loader in NOMAD.
- `imports` takes objects with an absolute local DLL `path` and a 64-digit hexadecimal `sha256`. Use a regular file, not a link or network share. New imports start off unless you include `"on": true`, which also requires switch permission. Use the returned `imported` IDs for later changes.

### Replace a local DLL in place

**To update an existing local mod, always use replace. Importing it again creates a duplicate.** Use `inspect` to find its ID (source `LOCAL`). Include it as `replace` in an import instead of adding another Library entry. For example, substitute the active profile ID, the mod ID, the absolute path and the actual SHA-256 of your build:

```json
{
  "profile": "PROFILE_ID",
  "imports": [{
    "replace": "MOD_ID",
    "path": "C:\\build\\Pilot.Core.dll",
    "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
  }]
}
```

- **Test local mods** includes both required permissions: **Import local mods** and **Change mod versions**. Use **One profile** unless another profile has the mod switched on. In that case, ask the player for **All profiles** access. Like **Replace the file** in the Library, replacement changes the shared file. Profiles that turn the mod on later get the new build.
- The ID and switches stay the same. Omit `on` and do not list the same ID in `versions`. To change a switch in the active profile, use `enable` or `disable` with switch permission.
- You can mix replacements, new imports and other changes in one batch. The returned `imported` IDs follow request order. Use each replacement ID once. NOMAD rejects unknown IDs, registry mods, mods managed by any pack and unchanged DLLs.

### Go back to the previous build

Before replacing a mod, note its `version` from `inspect`. NOMAD keeps the new agent build and the versions selected immediately before replacement in each profile. After a successful save, NOMAD removes older unmodified agent builds unless a Library Undo still needs them. A later replacement retries cleanup. Files added through the Library and older builds without an agent marker are kept.

To go back in the active profile, check that the previous version is still in `inspect` under `versions`. Use **Change mod versions** and send this batch with the IDs and version from `inspect`. This does not change other profiles.

```json
{"profile":"PROFILE_ID","versions":[{"id":"MOD_ID","version":"PREVIOUS_VERSION"}]}
```

## If a command fails

Check the JSON reply (`ok`, and `error` on failure). Exit codes: `0` success, `1` unsuccessful reply, `2` invalid invocation or input, `3` connection or communication failure.

- **No active session:** check the banner, account and settings folder. If access will not start, check that the settings folder is writable and supports private files.
- **Permission required or profile unavailable:** check `status` and `help`. Ask the player to change access only if the task needs it.
- **Game or manager busy:** close the game before edits. Finish setup or the broken-mod test, wait for downloads and pending changes, and resolve recovery or placement problems in NOMAD. Do not edit the manager's files directly.
- **Could not restore the previous deployment:** NOMAD could not undo all file changes. Close the game and use **Retry** in NOMAD to apply the original profile before sending another batch.
- **No complete reply, or verification or save failed:** do not repeat a change blindly. Check the Library, active profile and deployed files first. Use `inspect` if permitted. A lost reply does not mean the operation failed.
