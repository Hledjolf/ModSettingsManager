# Mod Settings Manager

An in-game settings window for Hytale servers. It shows every installed mod's `config.json` as checkboxes, number fields, text fields and dropdowns, and saves your changes safely. **It works with mods as they are**: a mod needs no code and no dependency to show up. Mods that want nicer labels, sections and ranges can ship a small optional sidecar file (see [docs/SIDECAR.md](docs/SIDECAR.md)).

Hytale server 0.8.1. MIT licensed.

Download it from [CurseForge](https://www.curseforge.com/hytale/mods/mod-settings-manager), [GitHub](https://github.com/Hledjolf/ModSettingsManager/releases) or [Nexus Mods](https://www.nexusmods.com/hytale/mods/176).

## Install

1. Put `ModSettingsManager-1.1.1.jar` in the server's `mods` folder. For singleplayer, use `%APPDATA%\Hytale\UserData\Mods\`.
2. Start the server once, so each mod writes its `config.json`.

Nothing else is needed. Mod Settings Manager finds every loaded plugin's config at boot.

## Opening the window

| Command | What it does |
| --- | --- |
| `/modsettings` or `/msm` | Opens the window. |
| `/modsettings <mod>` | Opens it on one mod (its name or `Group:Name`; a unique prefix is enough). |
| `/modsettings list` | Lists the mods with settings, and which have a sidecar, live apply or a pending restart. |
| `/modsettings show <mod>` | Prints a mod's settings with their current values. |
| `/modsettings show <mod> <key>` | Prints one setting; for a list, its items, one per line. |
| `/modsettings set <mod> <key> <value>` | Changes one setting, the same way Apply does. For a dropdown, the value or its label. Works from the server console. |
| `/modsettings add <mod> <key> <item>` | Adds an item to a list setting. |
| `/modsettings remove <mod> <key> <item>` | Removes an item from a list setting. |
| `/modsettings reload` | Looks for mods, configs and sidecars again (for example after adding a sidecar), and re-reads Mod Settings Manager's own config. Operators only. |
| `/modsettings access [<entry> moderator\|operator\|clear]` | Lists or changes the server's `Access` entries (see "Who sees and changes settings"). Operators only. |

`/settings` is left alone, since another mod uses it.

## The window

- **Left:** the mods with a config file, with a search box. The search matches mod names and the names and labels of their settings, so you can search for a setting without knowing which mod has it.
- **Right:** the selected mod's settings, grouped into sections when the mod has a sidecar. Hover over a label for its description, its key in the file and its default.
- **A gold `*`** marks each value you changed and haven't applied yet. The status line counts them.
- **Apply** checks every value (type, range, allowed options) and saves. If anything is invalid, nothing is saved and the status line says why.
- **Revert** throws away unapplied changes and shows the file's values again.
- **Reset to default** fills in each setting's default from the mod's sidecar. Review the marked values, then Apply or Revert.
- **The restart banner** lists the saved changes that take effect only after a restart. A mod with no sidecar and no live-apply hook gets this for every change, which is the safe assumption.
- **The warning banner** appears after a restart if a mod put a value back (see below).

### Controls

| Value in the file | Control |
| --- | --- |
| `true` / `false` | Checkbox |
| Whole number | Number field (no decimals) with `-` and `+` buttons |
| Number with a fraction | Number field with `-` and `+` buttons |
| Text | Text field |
| Text with options from the sidecar | Dropdown (showing the option's label, when the sidecar gives one) |
| List of text | Its items, read-only: change them with `/modsettings add` and `remove` |
| Other lists, nested objects, `null` | Read-only display: edit the file to change it |

When a sidecar gives a range (`min`, `max`), it appears next to the field and Apply enforces it.

**The `-` and `+` buttons** step a number up or down:

- **Step size:** the sidecar's `step`. Without one, whole numbers step by 1, and numbers with a fraction step by one unit of the default's last decimal (a default of `0.5` steps by 0.1, `0.25` by 0.01). With no default, the current value's decimals are used the same way.
- **Range:** a step never leaves `min`/`max`; it stops at the end. The button that would leave the range is disabled.
- **One step per click.** Hytale's raw pages have no press-and-hold event, so holding a button doesn't repeat.
- **A step is an edit like typing.** The row gets its `*`, and nothing is saved until Apply.
- **Clicking fast:** each click steps from the value in the field, and the server then sets the field to the result. A click that arrives while the page is still updating is dropped by Hytale, and then neither the field nor the saved draft changes, so the two always agree. In practice the server takes one step per page update, so very fast clicking can skip clicks.

**No sliders in 1.0.** Hytale's raw `.ui` pages have a slider control, but no vanilla page sets its range from the server, so whether that works can't be checked without a client. Numbers use number fields with steppers instead.

Nested objects show up as one read-only row, unless the mod's sidecar names a key inside them (such as `Seeder.CellSize`). Then each value inside that object gets its own control.

## Who sees and changes settings

There are three tiers: **everyone < moderator < operator.** A player is at the highest one they qualify for:

| Tier | Who |
| --- | --- |
| Operator | Operators (`/op add <player>`; they hold every permission), players with the permission `modsettings.edit` (`/perm user add <uuid> modsettings.edit`), the owner of a singleplayer world, and the server console |
| Moderator | Players with the permission `modsettings.moderator`. Hytale has no built-in moderator rank: grant it to whichever group your moderators are in |
| Everyone | Anyone else |

By default, as in 1.0, everyone can open the window and look, and only operators can change settings. A mod's sidecar can say otherwise, per mod, section or setting, with `access` (who sees it) and `edit` (who changes it):

- **A setting below your tier doesn't exist for you.** No row, no search match, nothing in `list` or `show`, and `set` answers as for a setting that doesn't exist. A mod with nothing left for you isn't listed.
- **A setting you can see but not change** shows its value read-only.
- **Tags** tell those who can see a restricted setting what others can't: "Operators only", "Moderators only", "Moderators change this".
- **A mod whose sidecar is rejected** is shown to operators only until it's fixed, so a typo can't publish settings its author meant to hide.

The server checks again on every Apply and every command, and a refused attempt is logged. Announcements (`AnnounceChanges`) go to the players who could have made the change.

**The server owner's controls** are two settings in Mod Settings Manager's own config (see "Configuration"): `WindowFor`, who may use Mod Settings Manager at all, and `Access`, which raises who sees and changes a mod's settings, or one setting, above what its author set. `Access` only raises: it never lowers what a mod's author set.

## How changes are saved

1. Every value is checked first.
2. The file is read again, so edits made by hand in the meantime are kept, and only the keys you changed are written.
3. The old file is kept as `config.json.msm-bak` (not `.bak`, which the server's own config codec uses).
4. The new file is written to a temporary file next to it, which is then renamed over the original, so a crash can't leave a half-written config.
5. Key order, keys Mod Settings Manager doesn't know, the file's indentation and every value are kept. The layout of lists and objects may be normalized: short lists of plain values are written on one line, longer ones one item per line, and a hand-written one-line object is expanded.
6. Each change is added to `mods/ModSettingsManager_ModSettingsManager/changes.log`, one line per key: time, player, mod, file, key, old value, new value (and, for a list, which item was added or removed).

Then, if the mod has the live-apply hook, Mod Settings Manager tells it what changed (on the server's main world thread). The mod says whether the change took effect live. If not, or if the mod has no hook, the change waits for a restart, and the window says so.

If the mod's hook throws, it has rejected the value. The value stays saved, but a restart would not apply it, so the window says "Saved, but <mod> could not apply: <settings>. See the server log." instead of "restart needed".

### Typing values in chat or the console

In `/modsettings set <mod> <key> <value>`, the value is everything after the key, as typed: spaces, commas and square brackets included, so `{day} of {monthName}, {year}` and `[{player}]` arrive unchanged. Hytale's command parser still reads the line first, so:

- A backslash is an escape character. Type each one twice: `D:\\Games\\notes` arrives as `D:\Games\notes`. A single backslash before anything other than `\ " ' , [ ]` is refused by the parser.
- Quotes around the whole value are removed: `"two  words"` arrives as `two  words`. To keep quotes, escape them: `\"quoted\"` arrives as `"quoted"`. Quotes inside a value (`say "hi" now`) are kept.
- An empty `[]`, a `[` inside another `[ ]`, a `]` with no `[` before it, and an unclosed quote are refused by the parser. Escape them (`\[`, `\]`, `\"`) to type them.

On the server console, the console itself removes backslashes before Hytale's parser sees the line: `D:\\Games\\notes` typed there arrives as `D:Gamesnotes`. Escapes therefore don't work from the console. Set values that need a backslash, or an escaped quote or bracket, from chat or the settings window.

The settings window has none of these limits.

### After a restart: "the mod put a value back"

Some mods save their in-memory settings when the server stops. That overwrites any edit made while the server was running. Mod Settings Manager remembers what it wrote (in `written.json`). After the next restart it checks each file. If a value went back, it logs a warning, shows a warning banner on that mod, and tags the mod `[put back]` in `/modsettings list` (details in `/modsettings show`). For such a mod, change the setting while the server is stopped, or ask its author to add the live-apply hook.

## Configuration

`mods/ModSettingsManager_ModSettingsManager/config.json`. These are editable in the window too, since Mod Settings Manager lists itself.

| Key | Default | Meaning |
| --- | --- | --- |
| `AnnounceChanges` | `false` | When someone applies a change, every online player who could have made that change gets a chat line saying who changed what. Applies live. |
| `HiddenPlugins` | `[]` | Plugin ids (`Group:Name`) to leave out of the window. Edit the file, then run `/modsettings reload`. |
| `WindowFor` | `"everyone"` | Who may open the window and use `/modsettings` at all: `everyone`, `moderator` or `operator`. Below it, the window doesn't open and every subcommand answers "Mod settings aren't available to you on this server." Applies live. |
| `Access` | `{}` | Raises who sees and changes settings. Each entry is a mod id (the whole mod) or `<mod id>/<key>` (one setting, and everything inside it), with `"moderator"` or `"operator"`, for example `{ "Example:Dominion": "operator", "Hledjolf:CalendarSeasons/Calendar.StartYear": "moderator" }`. It only raises, never lowers. Change it with `/modsettings access <entry> moderator\|operator\|clear` (or edit the file and run `/modsettings reload`); in the window it's read-only, and only operators see it. |

## Files

| File | What |
| --- | --- |
| `mods/<Group>_<Name>/config.json` | Each mod's config, as the mod wrote it. Mod Settings Manager edits it in place. |
| `mods/<Group>_<Name>/config.json.msm-bak` | The config as it was before the last change. |
| `changes.log` (in Mod Settings Manager's own folder, see below) | Every change, one line per key. |
| `written.json` (same folder) | Values written since the last restart, for the put-back check. |

Mod Settings Manager's own folder is `mods/ModSettingsManager_ModSettingsManager/`.

## Troubleshooting

- **A mod is missing from the list.** It has no `config.json` in its data folder yet. Start the server once, then run `/modsettings reload`. Mods that keep settings somewhere else can point to their file with a sidecar.
- **A click did nothing.** Hytale drops a click that arrives while the page is still updating. Click again.
- **"Its sidecar was rejected".** The mod's sidecar has an error. The server log has a line starting `[ModSettingsManager] Rejected sidecar` with the reason. The mod's settings still show, with inferred controls.

## For mod authors

Your mod already works with Mod Settings Manager if it keeps a `config.json` in its data folder. To add labels, descriptions, sections, ranges, dropdowns and defaults, ship a sidecar file. To apply changes without a restart, add one public method. Neither needs a dependency, and both are ignored when Mod Settings Manager isn't installed. See [docs/SIDECAR.md](docs/SIDECAR.md) and the schema in [schema/settings-sidecar.schema.json](schema/settings-sidecar.schema.json).

## Project layout

`core/` is game-agnostic plain Java: sidecar parsing, control inference, the JSON reader and writer, change diffing, settings stores, the settings controller and the window model. `adapters/hytale/` is the Hytale mod (plugin class, commands, the window's `.ui` pages and manifest). It builds into a single jar with `core/` merged in.

## Building from source

Source: https://github.com/Hledjolf/ModSettingsManager. Report problems at https://github.com/Hledjolf/ModSettingsManager/issues.

Java 25 JDK. The builds compile against your local game files, which are never bundled:
- **Hytale:** `HytaleServer.jar`. Set its path as `hytaleServerJar=<path>` in `~/.gradle/gradle.properties`; the default is the launcher install under `%APPDATA%`.

```
./gradlew check                         # the adapter checks and each jar's contents check
./gradlew :adapters:hytale:jar          # build/mods/ModSettingsManager-<version>.jar (Hytale)
./gradlew release                       # the Hytale release jar and zip in build/release/ (runs check first)
```

`checkAdapterBoundary` fails the build if anything under `core/` names a game API, and `checkAdapterIsolation` if one game's adapter depends on another's, so a game update breaks only that game's adapter.

## Game APIs used

What a game update could break. **Unstable** marks APIs the game doesn't offer as modding API, or that are reached by reflection.

**Hytale** (`adapters/hytale/`):
- Plugins and permissions: `PluginManager`, `PluginBase`/`JavaPlugin`, `PluginManifest`, `PermissionsModule`, `SingleplayerModule`.
- Commands: `AbstractAsyncCommand`, `CommandContext`, `ParserContext.getRawInput()`.
- The window: `InteractiveCustomUIPage`, `UICommandBuilder`, `UIEventBuilder`, the page manager.
- Threads: `Universe`, `World.execute`, `HytaleServer`'s task scheduler.
- **Unstable:** a mod's `onSettingsChanged` hook, found and called by reflection.

## License

MIT, copyright (c) 2026 Hledjolf. See [LICENSE](LICENSE). The sidecar format and schema are MIT too, so any mod may ship a sidecar freely.
