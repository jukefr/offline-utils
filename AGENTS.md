# AGENTS.md

Instructions for future agents working on this repository.

## Project overview

Offline Utils (`offline-utils`) is a **server-side only** mod for **Fabric and NeoForge**
that restores premium skins and adds password authentication on offline-mode Minecraft
servers.

- Display/project name: Offline Utils
- Internal mod id: `offline-utils` on Fabric and `offline_utils` on NeoForge
  (NeoForge ids cannot contain `-`)
- Fabric main class: `fr.juke.OfflineUtils`
- NeoForge main class: `fr.juke.OfflineUtils` (annotated with `@Mod`)
- Config file: `config/offline-utils.json` (same file on both loaders)
- Password file: `config/offline-utils-auth.json`
- GitHub: https://github.com/jukefr/offline-utils
- Modrinth: https://modrinth.com/mod/offline-utils (slug `offline-utils`)
- Licence: GPL-3.0

The mod is deliberately server-side only. Do not add client entrypoints, keybinds, or a
client-side requirement without a very good reason.

## Features and invariants

### Skin restoration

- The skin is resolved by username through the Mojang public APIs.
- The signed `textures` property is applied to a **copy** of the `GameProfile` during login.
  Some Minecraft versions pass an immutable profile, so never mutate it in place.
- Lookup happens on the login network thread through a mixin on
  `ServerLoginPacketListenerImpl#finishLoginAndWaitForClient` (Mojang mappings).
- Never block a login indefinitely: requests have a timeout and a failed lookup falls through
  to the default skin.
- Skin restoration is cosmetic. It is **not** proof of premium account ownership. Call this
  out in docs and command output; do not turn it into an auth check.

### Password authentication

- Passwords are PBKDF2-HMAC-SHA256 with a random salt. Never store or log plain text.
- `config/offline-utils-auth.json` is keyed by lowercase username.
- Unauthenticated players are frozen and cannot move, chat, break/place blocks, interact, or
  run commands other than `/login` and `/register`.
- Freezing is implemented by cancelling serverbound packets in `ServerGamePacketMixin`
  (`ServerGamePacketModernMixin` adds the two packet types that only exist from 26.2 on).
- `/login` and `/register` must stay usable while pending.
- Operators reset passwords with `/offlineutils reset <player>`.
- Sessions are opt-in (`auth.sessionMinutes = 0` by default) and keyed by username + IP.
- This is a password gate, not online-mode authentication. Never describe it as Mojang
  account verification.

## The most important rule

**Do not change the config keys or defaults without a migration.**

Current config is version 1:

```json
{
  "configVersion": 1,
  "auth": {
    "enabled": true,
    "minPasswordLength": 6,
    "maxPasswordLength": 128,
    "loginTimeoutSeconds": 120,
    "maxAttempts": 5,
    "sessionMinutes": 0
  },
  "skins": {
    "enabled": true,
    "timeoutMillis": 3000,
    "cacheMinutes": 360
  }
}
```

If a schema change is required, bump `configVersion`, keep the old keys readable, and add a
migration path in `OfflineUtilsConfig.sanitize()`.

## One checkout, eight build rows

This repository used to keep one git branch per Minecraft version. It does not any more: the
build is a single Gradle project that produces one installable JAR per **row**. The old
branches (`1.21.1`, `1.21.11`, `26.1.2`, `neoforge-1.21.1`, `neoforge-1.21.11`,
`neoforge-26.1.2`, `neoforge-26.3`) are still in git history and are the record of how each
version behaved before the port. Do not delete them, and do not resurrect them as a workflow.

Version and loader choice comes from `gradle/targets.properties`; `settings.gradle` turns each
entry into a subproject `:<loader>:<row>` whose `projectDir` is `<loader>/targets/<row>`.

| Row | Loader | Minecraft | Compat era | Java | Mixin level |
|---|---|---|---|---|---|
| `fabric-1_21_1` | Fabric | 1.21.1 | `1_21_1` | 21 | `JAVA_21` |
| `fabric-1_21_11` | Fabric | 1.21.11 | `1_21_11_26_1` | 21 | `JAVA_21` |
| `fabric-26_1_2` | Fabric | 26.1.2 | `1_21_11_26_1` | 25 | `JAVA_25` |
| `fabric-26_3` | Fabric | 26.3 | `26_2_plus` | 25 | `JAVA_25` |
| `neoforge-1_21_1` | NeoForge | 1.21.1 | `1_21_1` | 21 | `JAVA_21` |
| `neoforge-1_21_11` | NeoForge | 1.21.11 | `1_21_11_26_1` | 21 | `JAVA_21` |
| `neoforge-26_1_2` | NeoForge | 26.1.2 | `1_21_11_26_1` | 25 | `JAVA_25` |
| `neoforge-26_3` | NeoForge | 26.3 | `26_2_plus` | 25 | `JAVA_25` |

Rows exist only for versions that were tested against a real dedicated server. Do not add a
row to make the table look complete. The published ranges are wider than the rows on purpose:
the 26.2–26.3 jars are built from 26.3, the 26.1 jars from 26.1.2, and the Fabric 1.21.11 jar
declares `>=1.21.11 <1.22`.

Row fields, all required: `loader`, `minecraft`, `java`, `compat`, `mixinLevel`, `remap`,
`mappings`, `loaderVersion`, `apiVersion` (Fabric), `neoVersion` (NeoForge),
`minecraftRange` (NeoForge), and `modernMixins` (see below).

## Source layout

```
gradle.properties              identity: mod_name, mod_id, mod_package, mod_artifact, maven_group…
gradle/targets.properties      the eight rows
settings.gradle                builds :fabric:<row> / :neoforge:<row> from the row list
fabric/build.gradle            per-row Loom config, resource expansion, jar assembly
neoforge/build.gradle          per-row ModDevGradle config, toml expansion, jar assembly
common/src/main/java           code both loaders share byte for byte (auth, command, config, mixin, skin)
common/src/compat/<era>/java   the era shim, exactly one file: fr.juke.compat.Platform
common/src/main/resources      offline-utils.mixins.json, assets/offline-utils/icon.png
fabric/src/main/java           the Fabric entrypoint (OfflineUtils) and util/Paths
fabric/src/targets/<row>/java  code only that row compiles
fabric/src/targets/<row>/resources  resources only that row ships
fabric/src/main/resources      fabric.mod.json
neoforge/…                     the NeoForge entrypoint, util/Paths, META-INF/neoforge.mods.toml, per-row targets
scripts/smoke-all.py           installs each loader, boots a dedicated server per row
```

A row's source set is one flat list of directories: `common/src/main` → `<loader>/src/main` →
`common/src/compat/<era>` → `<loader>/src/targets/<row>`, plus any variant root the row names with
`sources=<path>`. Nothing shadows anything — javac compiles the list as one set, so a file that has
to differ for a group of rows no era covers needs its own root named on the row, and two files
declaring one class is `error: duplicate class`. Anything that would be identical in both loaders
belongs in `common/`; a fork of a shared file is a bug in the layout, not a per-loader difference.

`<loader>/src/main` holds only the two genuinely loader-specific files:

| File | Why it differs |
|---|---|
| `fr/juke/OfflineUtils.java` | Fabric `ModInitializer` vs NeoForge `@Mod` + `NeoForge.EVENT_BUS` |
| `fr/juke/util/Paths.java` | `FabricLoader.getInstance().getConfigDirectory()` vs `FMLPaths.CONFIGDIR.get()` |

Anything else that differs between loaders belongs behind `fr.juke.compat.Platform`.

## The compat eras

Three shims, one file each, in `common/src/compat/<era>/java`:

| Era | Rows | Difference |
|---|---|---|
| `1_21_1` | 1.21.1 | authlib getters, `source.hasPermission(int)`, and the login mixin mutates the profile in place |
| `1_21_11_26_1` | 1.21.11, 26.1.2 | record accessors, `Permissions.COMMANDS_*`, `setInvulnerable`, profile is copied |
| `26_2_plus` | 26.3 | record accessors, `Permissions.COMMANDS_*`, `setPermanentlyInvulnerable`, profile is copied |

`Platform` exposes `profileName`, `profileId`, `profileProperties`, `applyTextures`,
`setPermanentlyInvulnerable`, `canReload`, `canReset`, and `mutatesProfileInPlace`. Adding a
version that changes one of those means adding an era, not editing shared code.

The shims are shared by both loaders, so a NeoForge-only difference would need its own era or a
loader-local file — neither exists today.

## Two mixin configs

`offline-utils.mixins.json` ships in every row. Its `compatibilityLevel` is a template field
(`${mixin_level}`) expanded to `JAVA_21` or `JAVA_25` per row. Mixin rejects class files newer
than the configured level, so a 1.21.x row that inherits `JAVA_25` fails at runtime.

`offline-utils-modern.mixins.json` ships **only** in the two 26.3 rows, from
`src/targets/<row>/resources`, and registers `ServerGamePacketModernMixin`, which injects into
`ServerboundSpectatorActionPacket` and `ServerboundChatCommandSignedPacket`. Those packet
classes do not exist on 1.21.x or 26.1, so a class that mentions them cannot even load there.
Fabric gets the second config appended to `fabric.mod.json`'s `mixins` array; NeoForge gets a
second `[[mixins]]` block. Both come from the row's `modernMixins=true`.

## Toolchains

| Row range | Gradle | Build JDK | Plugin | Java target |
|---|---|---|---|---|
| 1.21.1 – 1.21.11 Fabric | 9.8.2 | 25 | Loom 1.19.4 + `loom.officialMojangMappings()` | 21 |
| 26.x Fabric | 9.8.2 | 25 | Loom 1.19.4, no mappings | 25 |
| NeoForge 1.21.x | 9.8.2 | 25 | ModDevGradle 2.0.148 | 21 |
| NeoForge 26.x | 9.8.2 | 25 | ModDevGradle 2.0.148 | 25 |

Gradle runs on JDK 25 for every row; a row's `java` field only sets the toolchain and
`options.release`. Build:

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk \
PATH=/usr/lib/jvm/java-25-openjdk/bin:$PATH \
./gradlew build --no-daemon                      # all eight rows

JAVA_HOME=/usr/lib/jvm/java-25-openjdk \
PATH=/usr/lib/jvm/java-25-openjdk/bin:$PATH \
./gradlew :fabric:fabric-26_3:build --no-daemon  # one row
```

Jars land in `<loader>/targets/<row>/build/libs/`. `build/libs` also holds a `-sources.jar`
that must not be published.

## API differences to remember

- **26.x authlib** uses record accessors: `profile.name()`, `profile.properties()`,
  `profile.id()`.
- **1.21.x authlib** uses JavaBean getters: `profile.getName()`, `profile.getProperties()`,
  `profile.getId()`.
- **26.x permissions** use `source.permissions().hasPermission(Permissions.COMMANDS_...)`;
  1.21.x uses `source.hasPermission(level)`.
- **26.x** `GameProfile` may be immutable; always rebuild it.
- **26.x** login listener field is `authenticatedProfile`; the injected method is still
  `finishLoginAndWaitForClient(GameProfile)`.
- NovaForge is not a thing. NeoForge uses `FMLPaths.CONFIGDIR.get()` in `Paths`.
- Do not mix in Yarn names: every row compiles against Mojang mappings.

## Testing

The build proves the eight jars compile. It does not prove a mixin applies, and this mod's
mixins are the risky part, so a row is only verified once a server has loaded it:

```bash
./gradlew build
python3 scripts/smoke-all.py                      # every row
python3 scripts/smoke-all.py fabric-26_3 neoforge-26_3
python3 scripts/smoke-all.py --port 25610 --timeout 600 neoforge-1_21_1
```

The script installs the real loader into `/tmp/offline-utils-smoke/<row>`, drops the row's jar
(plus Fabric API on Fabric) into `mods/`, boots a dedicated server with
`online-mode=false` and a loopback port, waits for the mod's `Loaded offline-utils` line
(falling back to vanilla `Done (` to know when to send `stop`), and requires a clean exit with
the world saved. It also passes `-Doffline-utils.verify-mixins=true`, which makes the entrypoint
load `ServerLoginPacketListenerImpl` and `ServerGamePacketListenerImpl` during startup: a mixin
that does not apply then breaks the boot instead of the first player login. The property is
unset in normal play and does nothing. A row that compiles but has never been booted is not verified — say so if you
did not run it.

The fastest manual smoke test is still a real server from the row's Gradle project:

```bash
cd neoforge && ./gradlew :neoforge-26_3:runServer   # same for fabric
```

## Git workflow

1. `main` holds the matrix. Work on a branch, land on a human decision.
2. Change shared code once in `src/main`, and only add an era shim when the API really moved.
3. Run `./gradlew build` and `scripts/smoke-all.py` before claiming a change works.
4. Bump `mod_version` in `gradle.properties` — one value now covers every row.
5. Tag and release: one tag per loader range, both jars attached (see below).

Never add GitHub Actions, Dependabot or any hosted CI; every check is local. Never push, tag
or publish without an explicit go-ahead.

## Release

A release is one version, one commit, one tag:

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew clean build      # eight jars
python3 scripts/smoke-all.py --work-dir ~/.cache/mod-smoke/rel    # eight rows green
gh release create <version> --target main --title <version> \
    --notes-file <notes> */targets/*/build/libs/*.jar             # skip *-sources.jar
```

One GitHub release per version carries all eight jars. On Modrinth the same eight jars become
eight versions, because a Modrinth version is one file for one loader on one game version — the
matrix does not reduce that count, it just makes them all come from one commit. List the **exact**
game versions that `scripts/smoke-all.py` actually launched, never the range the jar declares: a
jar that claims `>=26.2 <26.4` was only proven on 26.3. Fabric versions declare
`fabric-api` (`P7dR8mSH`) as a required dependency; NeoForge versions need none.

Versions already published stay listed. Archive a version only when it is genuinely broken, never
because a newer one exists — someone on an older Minecraft still needs the jar that matches it.

Everything outward — `git push`, `gh release`, a Modrinth upload — needs the boss's go-ahead in
the moment. Builds, tests and commits are local and free.

## Modrinth

- Project id: `OJwHbSmX`
- Project slug: `offline-utils`
- Environment: `server_only`
- Project body mirrors `README.md`
- Loaders: `["fabric"]` or `["neoforge"]`
- Use exact game versions for NeoForge; ranges are fine for Fabric metadata but list every
  supported game version in Modrinth's `game_versions`.

The token lives in `.env` (`MODRINTH_TOKEN=...`), must stay `chmod 600`, and must never be
printed or committed. If the project does not exist yet, create it in the Modrinth dashboard
before publishing versions; the API is for versions, not first-time project creation.

## Common pitfalls

- **Mutating GameProfile properties** — 26.x profiles can be immutable. Rebuild the profile.
- **Blocking login forever** — keep the Mojang timeout small and fail open.
- **Treating skins as auth** — never do this. Usernames are user-controlled in offline mode.
- **Mixin level** — a 1.21.x row with `JAVA_25` fails at runtime, not at build time.
- **Mentioning new packet classes in shared code** — they do not exist on older rows, so a
  shared class that references them fails to load. Put them behind a row or an era.
- **Authlib accessors** — record accessors on 26.x, getters on 1.21.x.
- **Permissions API** — changed in 26.x.
- **NeoForge mod id** — `offline_utils`, not `offline-utils`.
- **NeoForge metadata eras** — 1.21.x needs `modLoader="javafml"` and `loaderVersion="[1,)"`;
  26.x must not declare them.
- **Config path** — always go through `fr.juke.util.Paths`.
- **Plain-text passwords** — never log them, even at debug level.
- **`.env` and `run/`** — both are gitignored. Keep them out of commits.
