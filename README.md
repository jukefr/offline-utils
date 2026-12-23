# Offline Utils

Server-side premium skin restoration and password authentication for offline-mode Minecraft servers on Fabric and NeoForge.

[![Modrinth](https://img.shields.io/modrinth/dt/offline-utils?style=flat-square&logo=modrinth&label=Modrinth)](https://modrinth.com/mod/offline-utils)
[![GitHub release](https://img.shields.io/github/v/release/jukefr/offline-utils?style=flat-square&logo=github)](https://github.com/jukefr/offline-utils/releases)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)](https://github.com/jukefr/offline-utils/blob/main/LICENSE)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?style=flat-square&logo=ko-fi&logoColor=white)](https://ko-fi.com/cmoswipe)

> Server-side mod only. Players do not need to install anything.

Offline Utils restores Mojang skins by username on offline-mode servers and holds unauthenticated players in an empty dark void before spawning them into the world.

## What it does

- Restores signed Mojang skin textures by username during login before the player enters the world.
- Holds unauthenticated players in a pitch-black spectator void with no server-side player entity, no world chunks, no inventory, no join message, and no gameplay interaction until `/login` or `/register` succeeds.
- Supports per-player passwords (`/register` then `/login`) or a single shared global password (`auth.globalPassword`).
- Hashes all passwords with salted PBKDF2-HMAC-SHA256; plain-text global passwords written in config are hashed and rewritten on startup or reload.
- Optionally remembers authenticated sessions per username and IP for a configurable number of minutes.

## Install

1. Install Fabric Loader (with [Fabric API](https://modrinth.com/mod/fabric-api)) or NeoForge on your Minecraft server.
2. Download the matching jar from [Modrinth](https://modrinth.com/mod/offline-utils) or [GitHub Releases](https://github.com/jukefr/offline-utils/releases) and place it in `mods/`.
3. Set `online-mode=false` in `server.properties` and start the server to generate `config/offline-utils.json`.

| Loader | Minecraft versions | Build row |
| --- | --- | --- |
| Fabric | `1.21.1`, `1.21.11`, `26.1` to `26.1.2`, `26.2` to `26.3`, `26.4` to `26.4.1` | `fabric-1_21_1`, `fabric-1_21_11`, `fabric-26_1_2`, `fabric-26_3`, `fabric-26_4_1` |
| NeoForge | `1.21.1`, `1.21.11`, `26.1.2`, `26.2` to `26.3`, `26.4` to `26.4.1` | `neoforge-1_21_1`, `neoforge-1_21_11`, `neoforge-26_1_2`, `neoforge-26_3`, `neoforge-26_4_1` |

## Configuration

`config/offline-utils.json` (reload with `/offlineutils reload`):

```json
{
  "configVersion": 1,
  "auth": {
    "enabled": true,
    "globalPassword": "",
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

- `auth.enabled`: turns the password gate on or off.
- `auth.globalPassword`: leave empty (`""`) for per-player accounts. Set a plain-text password here (or via `/offlineutils globalpassword set <password>`) to switch to shared-password mode; plain-text values are hashed to `pbkdf2:sha256:...` automatically on load or reload, and existing per-player accounts in `config/offline-utils-auth.json` are preserved if you later clear it.
- `auth.minPasswordLength` / `auth.maxPasswordLength`: accepted password length range.
- `auth.loginTimeoutSeconds` / `auth.maxAttempts`: timeout and failed `/login` limit before disconnect.
- `auth.sessionMinutes`: `0` asks for a password on every join; a positive value remembers the same username and IP for that many minutes.
- `skins.enabled` / `skins.timeoutMillis` / `skins.cacheMinutes`: controls Mojang skin lookup, HTTP timeout, and in-memory cache lifetime (failed lookups never block login).

## Commands

| Command | Who | Description |
| --- | --- | --- |
| `/register <password> <password>` | Players | Creates a per-player password on first join (disabled in global-password mode). |
| `/login <password>` | Players | Authenticates and enters the server. |
| `/offlineutils reload` | Operators | Reloads `config/offline-utils.json` and hashes any plain-text `globalPassword`. |
| `/offlineutils status` | Operators | Shows auth status, mode (`per-player` or `global`), skin status, and stored account count. |
| `/offlineutils reset <player>` | Admins | Deletes a player's stored password so they can register again. |
| `/offlineutils globalpassword set <password>` | Admins | Hashes and saves a shared global password, clearing active sessions. |
| `/offlineutils globalpassword clear` | Admins | Clears the global password and returns to per-player mode. |

## Security notes

- Offline Utils is a server-side password gate and cosmetic skin lookup, not Mojang authentication. Skin restoration looks up usernames publicly and does not prove account ownership.
- Keep `config/offline-utils.json` and `config/offline-utils-auth.json` private; they store PBKDF2 password hashes.
- Prefer setting `auth.globalPassword` in `config/offline-utils.json` or from the server console so the plain-text password does not enter in-game command history.
- Session reuse (`auth.sessionMinutes`) is off by default because IP addresses can change or be shared.

## Build from source

Requires JDK 25 for Gradle (each row in `gradle/targets.properties` compiles to its own target Java release):

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew build   # all ten rows
python3 scripts/smoke-all.py --work-dir ~/.cache/mod-smoke/offline-utils
```

## License

GNU General Public License v3.0 or later (`GPL-3.0-or-later`). See [LICENSE](./LICENSE).
