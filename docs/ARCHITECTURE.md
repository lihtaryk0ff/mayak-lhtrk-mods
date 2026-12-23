# System Architecture — `mayak-lhtrk-mods`

This document describes the overall architecture of the **LHTRK-Mods** server-side Fabric suite for the **Mayak (`LHTRK sndct`)** Minecraft `26.3` (Java `25`) network.

---

## 1. High-Level Topology

The Mayak network consists of two Fabric backend servers behind a BungeeCord/Velocity-compatible proxy (with `[restart]` hold enabled):

```mermaid
flowchart LR
    Player["Minecraft 26.3 Client\n+ mayak-resourcepack.zip"]
    Proxy["Proxy (bungeecord:main)\n+ Restart Hold"]
    Main["MayakFabric (Survival / Main)\ncreativeServerMode = false\nAll 10 LHTRK modules"]
    Creative["MayakCreative (Creative)\ncreativeServerMode = true\nlhtrk-access, lhtrk-afk, lhtrk-placeholders"]
    BlueMap["BlueMap Web UI"]
    Panel["Pelican / Pterodactyl API"]

    Player <--> Proxy
    Proxy <--> Main
    Proxy <--> Creative
    Main <-->|"Forward ALL\n(tab_sync, acl_sync, chat_sync, meta_sync)"| Proxy
    Creative <-->|"Forward ALL\n(tab_sync, chat_sync, meta_sync)"| Proxy
    Main -->|"BlueMap API (5 MarkerSets)"| BlueMap
    Main -->|"POST /power {signal: restart}"| Panel
```

### World Dimensions on `MayakFabric`
- **`mayak:mayak` ("Маяк"):** Custom hub/main island dimension.
  - Guests (`!isFullPlayer`) are confined here in Adventure mode with protection & mob pacification.
  - Subbed non-staff players require **`mayakMinAdvancements = 100`** advancements to stay in `mayak:mayak` (enforced on `JOIN`, `/sub`, `AFTER_RESPAWN`, `AFTER_PLAYER_CHANGE_LEVEL`, and at the `mayak` portal).
  - Survival elytra flight and Wither summoning are blocked here.
  - `lhtrk-zones` build zoning applies exclusively in `mayak:mayak`.
- **`minecraft:overworld` ("Великі Землі"):** Main survival world where new subbed players start (`< 100` advancements).
- **`minecraft:the_nether` ("Незер") & `minecraft:the_end` ("Енд"):** Standard survival dimensions.

---

## 2. Module Dependency Graph

```mermaid
flowchart TD
    Core["lhtrk-core\n(Jar-in-Jar library)"]
    Access["lhtrk-access\nRoles · ProxyBridge · ActionBarBus · Streams"]
    Afk["lhtrk-afk\nAFK state · Stat/Adv pause"]
    Admin["lhtrk-admin\nTP · Restart · TestMode · ChatLogger"]
    Milestones["lhtrk-milestones\n50-adv broadcasts"]
    Night["lhtrk-night-skipper\nAdaptive smooth night skip"]
    Placeholders["lhtrk-placeholders\n13 placeholders · Cross-server TAB"]
    Portals["lhtrk-portals\nAABB portals · Protection · Proxy TP"]
    Profile["lhtrk-profile\nDialog UI v3 · Avatars · DMs · Wall"]
    Zones["lhtrk-zones\nZones v2 · Coops · BlueMap"]

    Core --> Access
    Core --> Afk
    Core --> Admin
    Core --> Milestones
    Core --> Night
    Core --> Placeholders
    Core --> Portals
    Core --> Profile
    Core --> Zones

    Access --> Afk
    Access --> Admin
    Access --> Milestones
    Access --> Night
    Access --> Placeholders
    Access --> Portals
    Access --> Profile
    Access --> Zones

    Afk --> Night
    Afk --> Placeholders

    Admin -. "setTestModeCheck callback\n+ optional reflection" .-> Access
    Zones -. "setCreativeAccessZoneCheck callback" .-> Access
    Zones -. "soft-dep MayakZonesAPI" .-> Profile
```

### Key Cross-Module Contracts
- **`lhtrk-core` (Jar-in-Jar):** Embedded into every module JAR via Gradle `include project(':lhtrk-core')`. Provides atomic JSON persistence (`LhtrkJson`), OP/console checks (`LhtrkPerms`), and PUA stripping + Ukrainian pluralization (`LhtrkText`).
- **`LhtrkAccessMod`:** Central authority for roles (`isFullPlayer`, `isSubscriber`, `isMedia`, `isModer`, `hasStaffAccess`, `isConsoleOrOp`), Mayak spawn coordinates (`getMayakSpawnX/Y/Z`, `setMayakSpawn`), advancement count caching (`getDoneAdvancementsCount`), and Creative transfer checks (`canTransferToCreative`, `transferToProxyServer`).
- **Callback Injection (zero circular dependencies):**
  - `lhtrk-admin` registers `LhtrkAccessMod.setTestModeCheck(TestModeManager::isInTestMode)`.
  - `lhtrk-zones` registers `LhtrkAccessMod.setCreativeAccessZoneCheck(...)` (checks whether player owns a zone or belongs to a coop).
- **Soft Dependency:**
  - `lhtrk-profile` wraps `MayakZonesAPI` inside `ZonesBridge` behind `FabricLoader.getInstance().isModLoaded("lhtrk_zones")`.

---

## 3. Cross-Server Communication (`ProxyBridge`)

Implemented in `mods/lhtrk-access/src/main/java/lhtrk_sndct/access/ProxyBridge.java`.

### Transport & Framing
- Uses plugin messaging channel **`bungeecord:main`** (`BungeePayload` registered on both `clientboundPlay` and `serverboundPlay`).
- Requires at least one online player on the server to act as the packet carrier.
- **Player transfer (`Connect`):** `writeUTF("Connect")`, `writeUTF(targetServer)`.
- **Broadcast (`Forward ALL`):** `writeUTF("Forward")`, `writeUTF("ALL")`, `writeUTF(subChannel)`, `writeShort(body.length)`, `write(body)`.
- **Incoming validation:** Raw packet length `4..40000`, body length `1..32768` bytes, parsed as UTF-8 JSON on the main server thread (`server.execute(...)`).
- **Authentication:** Every JSON payload carries a `secret` field verified against `accessConfig.proxySyncSecret` using constant-time `MessageDigest.isEqual`. If `proxySyncSecret` is blank, any secret is accepted (with a startup warning).

### Subchannels
| Subchannel | Direction | Frequency | Payload Summary |
| :--- | :--- | :--- | :--- |
| `lhtrk:tab_sync` | Both ↔ Both | Every 40 ticks (2s) | `server`, `secret`, `players[]` (`RemotePlayerInfo`: uuid, name, dim, role `0..4`, afk, testMode, ping, advancements, playtimeTicks, hasCustomBio, skin). Snapshots expire after `7000ms`. Skins stripped if >32 KB. |
| `lhtrk:acl_sync` | Main → Creative | Every 1200 ticks + `/sub`, `/unsub` | `secret`, `subscribers[]`, `media[]`, `moders[]` (max 4096 entries). Applied only when `creativeServerMode == true`. |
| `lhtrk:chat_sync` | Both ↔ Both | On global chat message | `server`, `senderUuid`, `senderName`, `role`, `dim`, `message` (PUA-stripped, max 256 chars). Anti-loop drops packets where `payload.server == localServer`. |
| `lhtrk:meta_sync` | Both ↔ Both | Every 600 ticks + before proxy TP | `server`, `secret`, `advancements`, `survivalPlaytimeTicks`, `creativePlaytimeTicks`, `customBio`. Persisted to `config/lhtrk_sync_cache.json`. |

---

## 4. Unified ActionBar Multiplexer (`ActionBarBus`)

Implemented in `mods/lhtrk-access/src/main/java/lhtrk_sndct/access/ActionBarBus.java`.

Multiple systems (restarts, protection alerts, portal charging, zone entry/exit, night skip) share Minecraft's single ActionBar slot. Instead of overwriting one another, all modules call `ActionBarBus.set(player, channel, priority, message, ttlMs)`:

| Channel Constant | Name | Priority | Producer |
| :--- | :--- | :---: | :--- |
| `CH_RESTART` | `restart` | `100` | `RestartScheduler` (`lhtrk-admin`) |
| `CH_ALERT` | `alert` | `90` | `LhtrkPortalsMod` protection, `WitherSkullBlockMixin` (`lhtrk-admin`) |
| `CH_PORTAL` | `portal` | `80` | `LhtrkPortalsMod` charge progress bar |
| `CH_ZONE` | `zone` | `60` | `LhtrkZonesMod` region entry/exit |
| `CH_SLEEP` | `sleep` | `40` | `LhtrkNightSkipperMod` sleeping count & warp status |

- Displays up to **`MAX_VISIBLE_CHANNELS = 2`** active entries sorted by `priority DESC`, then `updatedAtMs DESC`, joined by `"  │  "` (`#525B6B`).
- Ticks every 5 server ticks; re-sends keepalive every `1000ms` so active messages never fade prematurely; sends `Component.empty()` once all channels expire.

---

## 5. Server Disk & Config Layout

All JSON writes use `LhtrkJson.writeAtomic(...)` (`.tmp` file + atomic rename with fallback) to prevent corruption on crash.

```text
<server-root>/
├── subscribers.json                    # lhtrk-access: Player whitelist
├── media.json                          # lhtrk-access: Media whitelist + Twitch/YT handles
├── moder.json                          # lhtrk-access: Moderator whitelist
├── logs/chat/
│   └── YYYY-MM-DD.log                  # lhtrk-admin: ChatLogger (Europe/Kyiv)
└── config/
    ├── lhtrk_access.json               # lhtrk-access: roles, guest rules, proxy, streams
    ├── lhtrk_mayak.json                # lhtrk-access: Mayak dimension spawn (x, y, z)
    ├── lhtrk_sync_cache.json           # lhtrk-access: ProxyBridge persistent meta cache
    ├── lhtrk_admin.json                # lhtrk-admin: TP names, PUA chat filter
    ├── lhtrk_restart.json              # lhtrk-admin: scheduled/tech restart + Pelican API
    ├── lhtrk_testmode/                 # lhtrk-admin: per-UUID survival/test/adv/container backups
    ├── lhtrk_afk.json                  # lhtrk-afk: timeout, particles, pause flags
    ├── lhtrk_milestones.json           # lhtrk-milestones: step, interval, sounds, templates
    ├── lhtrk_milestones_state.json     # lhtrk-milestones: highest announced tier per UUID
    ├── lhtrk_night_skipper.json        # lhtrk-night-skipper: adaptive ratio, warp speed, grace
    ├── lhtrk_placeholders.json         # lhtrk-placeholders: badges, world names/icons, labels
    ├── lhtrk_portals.json              # lhtrk-portals: portal definitions & messages
    ├── lhtrk_profile_badges.json       # lhtrk-profile: custom badge definitions (10 defaults)
    ├── lhtrk_profiles/
    │   ├── index.json                  # lhtrk-profile: fast UUID<->name index
    │   ├── <uuid>.json                 # lhtrk-profile: profile data, showcases, friends, wall
    │   ├── <uuid>.rgb                  # lhtrk-profile: raw 256×256×3 RGB avatar buffer
    │   └── dms/<minUuid>_<maxUuid>.json# lhtrk-profile: DM thread (max 60 messages)
    ├── lhtrk_zones.json                # lhtrk-zones: zones, sub-zones, POIs, rules
    └── lhtrk_coops.json                # lhtrk-zones: coops, votes, leave cooldowns, firstSeen
```

---

## 6. Build & CI/CD Pipeline

- **Build (`build.gradle`):**
  - `./gradlew test build` compiles all modules against Java 25 / Minecraft 26.3, runs all JUnit 5 suites, copies non-sources JARs into `build/mods/`, and runs `packageResourcePack` to generate `build/mods/mayak-resourcepack.zip` (sorted entries, forward slashes, `BEST_COMPRESSION`) + `.sha1`.
- **CI (`.github/workflows/build.yml`):**
  - Runs on every PR and branch push (`main`, `dev`, `feat/**`, `fix/**`, `chore/**`).
  - Executes `./gradlew test build`, bundles `LHTRK-Mods-all.zip` with `7z` max Deflate, validates zip integrity, asserts `pack.mcmeta` + font JSONs exist and zero Windows `\` paths exist inside `mayak-resourcepack.zip`.
- **Release (`.github/workflows/release.yml`):**
  - Triggered by pushing a `v*` tag (or manual `workflow_dispatch`).
  - Publishes GitHub Release containing `mayak-resourcepack.zip`, `.sha1`, all individual module JARs, and `LHTRK-Mods-all.zip`, with auto-generated `server.properties` snippet.
