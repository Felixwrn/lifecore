# LifeCore 2.2

A lives and game-mode plugin for **Minecraft 26.4**, **Java 25**, and Spigot/Paper.
Install the current **WRN-API** plugin alongside LifeCore.

## v2.2 features

- **Language system:** every player-facing text comes from `lang/<code>.json`. English and German are bundled; new players follow their Minecraft client language, and `/lang` changes it immediately. Server owners can override single texts or add languages with their own files.
- **Lives administration:** `/lives get|set|add|remove|revive|history` works from the console and for offline players. Every change of lives is recorded in an audit log: who changed whose lives, when, from what to what and why.
- **Elimination and revival:** eliminations ban the player profile (UUID) instead of the name, optionally only for a time set per mode. Players can give one of their own lives to revive an eliminated teammate, and modes can let players withdraw lives as tradable items.
- **PlaceholderAPI and events:** placeholders such as `%lifecore_lives%` for scoreboards and tab lists, and Bukkit events for other plugins.
- **Marketplace removed:** the online catalogue, `/market` and its settings are gone. Online challenges, AI and the manual builder remain.

## Earlier features

- **Reworked MySQL storage:** Hikari connection pool, scoped JDBC resources, schema versioning, legacy `lives` table migration, and asynchronous serialized writes. Lives, language, challenge progress and completed challenges share one immutable player profile. Failed writes remain pending for retry; database failures never silently switch storage or create replacement players. Atomic YAML storage remains the default.
- **AI Mode Builder:** `/mode ai <id> <description>` converts text into a validated declarative mode using OpenAI. The result opens as a preview; save or activate it explicitly. AI cannot install code or execute commands.
- **GUI Mode Builder:** create/edit a mode without AI; adjust starting/max lives, death loss, life stealing, amount, elimination behavior, ban duration, revival, life items, icon, name and description. Saved modes actually control the death/kill gameplay rules.
- **Online Challenges:** configurable verified index, block/mob/craft objectives, persistent capped progress and one-time completion. Rewards are real Minecraft XP, not a displayed number.
- **Auto Update System:** periodic GitHub stable-release checks; an optional automatic download verifies a release-bound manifest and the actual plugin JAR before staging it in Bukkit's update directory. A server restart applies the staged update; the running plugin is never hot-swapped.
- **Online controls:** HTTPS host allowlist, bounded request/body timeouts, download limits, and background I/O. Online features can be disabled independently of local gameplay and the manual builder.

## Build and install

```sh
mvn -B -ntp clean verify
```

Use JDK 25. Install `target/lifeplugin-2.2.0.jar` and WRN-API into the
`plugins/` folder of a Minecraft 26.4 server; older servers reject this build.
MySQL connector and connection-pool dependencies are shaded into the LifeCore
JAR. No separate JDBC JAR is required. PlaceholderAPI is optional; LifeCore
registers its placeholders when it is installed.

The first start creates configuration, built-in mode definitions and a local
stone-mining challenge. New players receive the active mode's starting lives;
existing balances are preserved when changing modes. Increasing a balance stops
at the active mode's cap; a legacy balance above a new cap is not reduced as a
side effect of earning a life. Modes can eliminate players through a ban or
spectator mode; see [Elimination, revival and life items](#elimination-revival-and-life-items).

## Commands

| Command | Purpose | Permission |
| --- | --- | --- |
| `/mode` or `/modegui` | Open the mode selector | `life.mode` |
| `/mode list` / `/mode set <id>` | List or activate a saved mode; console supported | `life.mode` |
| `/mode create <id>` / `/mode edit <id>` | Open the manual builder | `life.mode` |
| `/mode ai <id> <description>` | Generate a mode preview | `life.mode`, `life.ai` |
| `/lives` (`/livesgui`) | Lives menu for online players | `life.admin` |
| `/lives get <player>` | Show a player's lives | `life.admin` |
| `/lives set <player> <0-10000>` | Set lives; 0 eliminates | `life.admin` |
| `/lives add\|remove <player> <amount>` | Add or remove lives | `life.admin` |
| `/lives revive <player> [lives]` | Revive an eliminated player or lift a leftover LifeCore ban | `life.admin` |
| `/lives history <player>` | Last 10 audit log entries of a player | `life.admin` |
| `/revive <player>` | Give one of your lives to an eliminated player | `life.revive` |
| `/withdraw [amount]` | Withdraw lives as life items | `life.withdraw` |
| `/lang [auto\|<code>]` (`/langgui`) | Choose the language, or open the menu | `life.language` |
| `/challenge` | Show personal objectives/progress | `life.challenge` |
| `/challenge refresh` | Fetch missing online challenge definitions | `life.challenge`, `life.online` |
| `/lifecore status` / `/lifecore flush` | Service status or acknowledged data flush | `life.admin` |
| `/lifecore reloadlang` | Reload the language files | `life.admin` |
| `/lifecore update [check\|download]` | Check or stage a verified update | `life.admin`, `life.update` |

`<player>` is an online player's name, or the name or UUID of a player who has
joined before; offline players' data is loaded for the change. `set` and `add`
stop at the active mode's maximum. Admin permissions default to operators;
language, challenge, revive and withdraw access default to all players.
`life.admin` includes mode, AI, online-refresh and update permissions. Menus check both their owner and current permissions on
every action, protect top/bottom inventories and drag operations, and defer
inventory changes to the next server tick. Chat prompts expire, accept `cancel`
or `/cancel`, and are removed on disconnect or shutdown.

## Languages

English (`en`) and German (`de`) are bundled. With `settings.default-language:
auto` new players get the language of their Minecraft client (an exact match
such as `pt_br` first, then the base language, otherwise English). A fixed code
such as `de` gives new players that language instead. Players change their own
choice with `/lang <code>`, `/lang auto` or the menu; the change applies at once.
Players from 2.1 keep their stored DE/EN choice.

To change texts or add a language, put `<code>.json` into
`plugins/LifeCore/lang/` and run `/lifecore reloadlang`. A file with a bundled
code overrides only the keys it contains; any other valid code
(`[a-z]{2,3}`, optionally followed by `_` and a region such as `pt_br`) adds a
language, with English for missing keys. Use the keys of the bundled
[`en.json`](src/main/resources/lang/en.json); unknown keys are ignored. Texts may
contain `§` color codes and the `{placeholders}` of the original text; a value
inserted for a placeholder, such as a player name, is always plain text. Invalid
files are skipped with a warning in the console (limits: 256 KiB per file, 64
files, 1,024 characters per text).

## Lives administration and audit log

`/lives` changes lives from the console or in game, including players who are
offline. Every change of lives (deaths, kills, admin commands, revivals, life
items and ended bans) first fires a cancellable event and is then appended to
`plugins/LifeCore/audit.log` as one tab-separated line:

```text
2026-12-17T18:30:00Z	Admin	<uuid>	Alex	3	1	ADMIN
```

The columns are time (UTC), actor, player UUID, player name, old and new lives,
and cause (`DEATH`, `KILL_STEAL`, `ADMIN`, `REVIVE`, `REVIVE_DONATION`,
`WITHDRAW`, `REDEEM`, `BAN_EXPIRED`). At 1 MiB the log is rotated to
`audit.log.1` and up to five old files are kept. `/lives history <player>` and
the history button in the lives menu show the latest entries.

## Elimination, revival and life items

A player with 0 lives is eliminated. Modes with `ban-on-zero` ban the player's
profile (UUID); with `ban-minutes` greater than 0 the ban ends after that time
(at most 525,600 minutes, one year), with 0 it is permanent. Online players are
kicked with the remaining time; players who are offline are banned at once.
When a timed ban has ended, the player's next join restores
`elimination.lives-after-ban` lives (default 1, capped at the mode's maximum).
Modes without a ban turn eliminated players into spectators; a revival returns
them to their previous game mode at their respawn point.

LifeCore only ever adds and lifts bans with the source `LifeCore` (including the
name bans of 2.1); bans from other sources, such as a moderator's ban, are never
replaced or lifted.

Modes with `allow-revive: true` let a player give one of their lives to an
eliminated player with `/revive <player>`. The reviver needs at least 2 lives;
the target comes back with 1 life. Admins can revive in every mode with
`/lives revive <player> [lives]` (default: the mode's starting lives).

Modes with `life-items: true` allow `/withdraw [amount]` (1 to 64; at least one
life stays with the player). The lives become items of `life-items.material`
(default `NETHER_STAR`) that can be traded or stored. Right-click redeems one
life up to the mode's maximum; while looking at a chest, door or similar block,
sneak to redeem. Life items cannot be used as crafting ingredients.

The new mode fields are set in the mode builder (`/mode edit <id>`) or in the
mode file (`ban-minutes`, `allow-revive`, `life-items`). The new built-in
`timeout` mode uses a 24-hour ban with revival. On new installations
`lifesteal` also allows revival and life items.

## PlaceholderAPI and developer API

With [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/)
installed, LifeCore registers these placeholders:

| Placeholder | Value |
| --- | --- |
| `%lifecore_lives%` | Lives of the player |
| `%lifecore_max_lives%` / `%lifecore_starting_lives%` | Limits of the active mode |
| `%lifecore_mode%` / `%lifecore_mode_id%` | Name and ID of the active mode |
| `%lifecore_eliminated%` | PlaceholderAPI's true/false text |
| `%lifecore_language%` | The player's language code |
| `%lifecore_hearts%` | Lives as colored hearts (at most 20) |

Player values are empty while the player's data is not loaded, for example for
a player who has not joined since the server started.

Plugins that declare `depend` or `softdepend: [LifeCore]` can listen to
`de.felix.lifeplugin.api.event.LivesChangeEvent` (cancellable; old and new
lives, cause, actor), `PlayerEliminateEvent` (ban and its end) and
`PlayerReviveEvent`. They are called on the server thread before (change) or
after (elimination, revival) the new lives are stored.

## Storage configuration and upgrades

`storage.type: FILE` uses versioned `players.yml`. `MYSQL` uses the configured
server/database with Hikari pooling. Configure `storage.mysql` in the server's
private LifeCore `config.yml`; the password can instead come from
`LIFECORE_MYSQL_PASSWORD` (or the name in `password-env`). Production defaults
use `ssl-mode: VERIFY_IDENTITY`; configure the database CA/trust as required by
Connector/J. No credentials belong in this repository or in issue reports.

On upgrade, missing profiles import legacy `config.yml` lives/challenge progress
and the old `lives.yml`; existing stored profiles take precedence. MySQL also
imports the old `lives(uuid,lives)` table only where a new player row is absent.
Legacy source files/tables are retained. Completed legacy challenge progress is
marked completed rather than awarding an old objective again. Back up these
sources before an upgrade. Switching between FILE and MYSQL is an operator
migration task; selecting a different backend does not copy all data from the
previous backend automatically.

Player data is loaded before login on an asynchronous login thread. New logins
are deferred if initialization/storage is unavailable. Reads during gameplay use
the cache; mutations queue serialized writes. Disconnect, periodic flush and
shutdown flush pending snapshots. This does not replace database/backups or
protect against abrupt host/power loss before a write is acknowledged.

### Upgrading from 2.1

- The marketplace has been removed: `/market`, `life.market`,
  `marketplace.catalog-url` and `online.refresh-on-start` no longer exist. The
  obsolete settings are removed from `config.yml` on the first start. Modes and
  challenges installed from the marketplace are ordinary local files and stay.
  Modes stored by LifeCore 1.x below `marketplace.<id>` in `config.yml` are still
  imported once.
- Existing mode files load unchanged. Without the new fields they behave as in
  2.1: `ban-minutes: 0` (permanent), `allow-revive: false`, `life-items: false`.
  Built-in modes that already exist are not overwritten; the new `timeout` mode
  is added.
- `languages.yml` is no longer used and can be deleted.

## AI configuration

Enable `ai.enabled` and provide `LIFECORE_OPENAI_API_KEY`, or a key in the server's
private `ai.api-key` setting. `api-key-env`, `model`, `endpoint` and timeout are
configurable. The default endpoint is OpenAI Chat Completions with
`gpt-4.1-mini`. No key is bundled; missing configuration leaves manual mode
creation available. AI responses must match the supported JSON schema and are
validated with the same rules used by the manual builder.

Only an explicit admin request invokes the paid provider. Development tests use
local HTTP fixtures; they do not validate a live account, model entitlement or
billing. An existing mode can be replaced only by explicitly saving its preview.

## Online challenges

The default challenge index is `online/challenges/index.json` in this repository
on `main`. Its URL and the allowed HTTPS hosts are configurable. Each entry names
a challenge file and the SHA256 of its exact bytes; remote changes require
refreshing the digest. Existing local challenge definitions are retained during
automatic refresh.

Supported challenge fields are `id`, `name`, `type`, `target`, `goal`, `reward`
(XP). Events are `BREAK_BLOCK`, `KILL_MOB`, `CRAFT_ITEM`; the old `Break Stone`
format still works. IDs are bounded lowercase filenames and content is strictly
parsed and validated before it is saved. See the checked-in
[index](online/challenges/index.json) and [challenge](online/challenges/stone_miner.yml).

Challenge completion is persisted before XP is scheduled on the main thread.
Completion is at most once, but XP delivery is not transactional with Minecraft:
a crash, disconnect, plugin shutdown or failed persistence can withhold the XP.
It is not automatically paid again after such a failure. Live craft/block/mob
counts and GUI appearance should also be checked with test players.

## Verified automatic updates

Checks run on startup and periodically when `online.enabled` and update checks
are configured. `updates.auto-download` defaults to **false**. Enabling it
stages compatible, newer stable releases automatically; otherwise use
`/lifecore update download`. Existing local plugin files are not overwritten
while the server is running.

A compatible stable GitHub release must attach both the final plugin JAR and
`lifecore-update.json`. The manifest binds its version, Minecraft `26.4`, exact
release-asset JAR URL and SHA256. The downloader also checks `plugin.yml`, main
class and archive limits; other plugins and prereleases are rejected.

Updates never cross Minecraft versions. LifeCore 2.1.0 (Minecraft 26.3) therefore
does not offer or stage later releases: after upgrading the server to 26.4,
replace the JAR manually once. From 2.1.1 on, 26.4 releases such as 2.2.0 are
found automatically.

Maintainers can create a manifest from the exact built JAR:

```sh
python3 tools/create-update-manifest.py target/lifeplugin-2.2.0.jar \
  --repository Felixwrn/lifecore --tag v2.2.0 \
  --output target/lifecore-update.json
```

The release workflow builds and publishes these two assets when a maintainer
pushes a matching stable version tag. It can also be started manually on `main`
(Actions → Publish verified update → Run workflow, also in GitHub Mobile): it
then releases the POM version, creates its tag on the tested commit and stops if
that tag already exists. The POM, plugin descriptor and tag version must agree.
Release notes come from `.github/release-notes/<tag>.md` when that file exists;
its `@@JAR_SHA256@@` and `@@MANIFEST_SHA256@@` placeholders are filled in from
the published files. Otherwise GitHub generates the notes. No tag/release is
created by a normal PR build.

## Validation

`mvn clean verify` runs mode/AI HTTP fixtures, update HTTP+TLS tests, data
restart/error tests, challenge progress/reward scheduling, menu access and chat
lifecycle tests, language file and audit log tests, and the life, ban and
revival rules against an in-memory Bukkit server. To include the real MySQL/MariaDB test,
point `LIFECORE_TEST_MYSQL_URL`, `LIFECORE_TEST_MYSQL_USER` and
`LIFECORE_TEST_MYSQL_PASSWORD` at a **disposable test database**: the integration
test drops its fixture tables. GitHub Actions supplies an isolated MariaDB
service and executes this test. Application TLS verification remains enabled;
only the local/CI disposable database fixture uses plaintext JDBC.

These automated checks do not represent a production server load test, live AI
provider call, a PlaceholderAPI installation or a manual multiplayer/GUI
playthrough.
