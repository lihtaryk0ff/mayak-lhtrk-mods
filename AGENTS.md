# AGENTS.md — AI & Developer Handoff Guide for `mayak-lhtrk-mods`

> **Purpose:** Single-file onboarding cheat-sheet for any AI coding agent (Claude Code, Cursor, Codex, Antigravity, Copilot, etc.) or human developer picking up this repository.
> For deep dives, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/RESOURCEPACK.md](docs/RESOURCEPACK.md), and [docs/mods/](docs/mods/).

---

## 1. Project Snapshot

- **What this is:** Server-side Fabric mod suite (10 custom modules + shared JiJ library `lhtrk-core`) and bundled server resource pack (`resourcepack/`) for the **Mayak (`LHTRK sndct`)** Minecraft server network.
- **Target stack:**
  - **Minecraft:** `26.4.1` (official **Mojang mappings** — NOT Yarn!)
  - **Fabric Loader:** `0.20.1` (`>=0.16.0`)
  - **Fabric API:** `0.170.1+26.4.1`
  - **Java:** `25` (`options.release = 25`)
  - **Gradle:** `9.9.0` with `fabric-loom 1.20.2` (versions centralized in `gradle/libs.versions.toml`)
  - **Optional/External Mods:** `placeholder-api 3.3.0+26.4`, `sgui 2.3.0+26.4`, `bluemap-api 2.8.4`
  - **Current Version:** `gradle.properties` (`version=1.14.6`)

---

## 2. Repository Layout

```text
mayak-lhtrk-mods/
├── AGENTS.md                   # You are here (AI handoff & invariants)
├── README.md                   # Public overview & quick start
├── CONTRIBUTING.md             # Git Flow & PR/CI rules
├── CHANGELOG.md                # Release history
├── build.gradle                # Root build + copyModJar + packageResourcePack
├── settings.gradle             # Subproject registration
├── gradle.properties           # Single version source of truth
├── gradle/libs.versions.toml   # Centralized dependency versions
├── .github/workflows/
│   ├── build.yml               # PR/push CI: ./gradlew test build + RP integrity checks
│   └── release.yml             # Tag v* release: RP + individual JARs + LHTRK-Mods-all.zip
├── docs/
│   ├── ARCHITECTURE.md         # System topology, ProxyBridge, ActionBarBus, disk layout
│   ├── RESOURCEPACK.md         # Font JSONs, PUA codepoint map, 6 themes, 256px cap
│   └── mods/                   # Per-module technical specs (10 files)
├── resourcepack/               # Server resource pack (pack_format min [97, 0])
└── mods/
    ├── lhtrk-core/             # Shared utilities (bundled via Jar-in-Jar)
    ├── lhtrk-access/           # Roles, Guest sandbox, Mayak protection, ProxyBridge, ActionBarBus, Streams
    ├── lhtrk-admin/            # Staff TP, /techrestart, /testmode, ChatLogger, Wither ban, heightmaps
    ├── lhtrk-afk/              # Auto-AFK, stat/advancement pause, anti-push input check
    ├── lhtrk-milestones/       # Every-50-advancements server broadcasts & tiered fanfare
    ├── lhtrk-night-skipper/    # Smooth adaptive night skip across Overworld + Mayak
    ├── lhtrk-placeholders/     # 13 Placeholder API placeholders + cross-server TAB sync/sorting
    ├── lhtrk-portals/          # Custom AABB portals, ItemDisplay surface, protection, proxy portals
    ├── lhtrk-profile/          # Native Dialog UI v3 profiles, 6 themes, HD avatars, friends, DMs, wall
    └── lhtrk-zones/            # Mayak build zones (levels 0..3), grants, leaderless /coop, BlueMap
```

---

## 3. Module Dependency Graph

```text
                        lhtrk-core (JiJ into all modules)
                                       │
                                 lhtrk-access
       ┌──────────┬──────────┬─────────┼──────────┬──────────┬──────────┐
       ▼          ▼          ▼         ▼          ▼          ▼          ▼
  lhtrk-afk  lhtrk-admin  lhtrk-   lhtrk-     lhtrk-     lhtrk-     lhtrk-
       │      (optional   milestones portals  profile    zones      night-skipper
       │       reflect:                        (soft-dep  (injects   (also depends
       │       TestMode)                        Mayak     creative   on lhtrk-afk)
       ▼                                        ZonesAPI) zoneCheck)
  lhtrk-placeholders (depends on lhtrk-access, lhtrk-afk, placeholder-api)
```

- **Shared JiJ library:** `lhtrk-core` is **not** shipped as a standalone JAR; every other module embeds it via `include project(':lhtrk-core')`.
- **Soft/callback integrations (no circular Gradle dependencies):**
  - `lhtrk-admin` depends on `libs.sgui` for `TestModeGui` (pure-vanilla 9×6 chest GUI) and injects 4 hooks into `LhtrkAccessMod`: `setTestModeCheck(...)`, `setTestModePortalCheckHook(...)`, `setTestModeAdvancementsOverride(...)`, and `setTestModeRoleOverride(...)`.
  - `lhtrk-zones` injects its zone/coop membership predicate into `LhtrkAccessMod.setCreativeAccessZoneCheck(...)`.
  - `lhtrk-profile` checks `FabricLoader.getInstance().isModLoaded("lhtrk_zones")` inside `ZonesBridge` before calling `MayakZonesAPI`.
  - `lhtrk-milestones` and `lhtrk-placeholders` optionally reflect `lhtrk_sndct.admin.TestModeManager.isInTestMode(ServerPlayer)`.

---

## 4. Build, Test & Release Workflow

- **Always develop on a feature branch** (`feat/*`, `fix/*`, `docs/*`, `chore/*`) and open a **Pull Request** into `main` (or `dev`).
- **Local / CI verification command:**
  ```bash
  ./gradlew test build
  ```
  Outputs all module JARs + `mayak-resourcepack.zip` + `mayak-resourcepack.zip.sha1` into `build/mods/`.
- **JUnit 5 test suites (run automatically in CI `build.yml`):**
  - `lhtrk-access`: `ActionBarBusTest`, `CombatDamageTest`, `ProxyBridgeTest`
  - `lhtrk-night-skipper`: `PluralPlayersTest`
  - `lhtrk-placeholders`: `CrossServerTabOrderTest`, `ResourcePackIntegrityTest`, `TabAdvancementsTest`
  - `lhtrk-portals`: `PortalChunksTest`
  - `lhtrk-profile`: `ProfileDialogFontTest`, `ProfileStorageCacheTest`
  - `lhtrk-zones`: `ZoneNameAndBoundsTest`, `ZonesV2AndCoopTest`
- **Releasing:** Bump `version` in `gradle.properties`, update `CHANGELOG.md`, merge PR after green CI, then push tag `vX.Y.Z`. `.github/workflows/release.yml` automatically builds and publishes the GitHub Release.

---

## 5. Critical Invariants & Gotchas (Read Before Editing!)

1. **Minecraft 26.3 Mojang Mappings & Fabric API 0.169.4:**
   - Dimension change event is **`ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL`** (NOT legacy `ServerEntityWorldChangeEvents`).
   - Resource/identifier class is `net.minecraft.resources.Identifier` (NOT `ResourceLocation`).
   - Always defer `player.teleportTo(...)` via `server.execute(...)` when triggered inside a dimension-change or portal-transfer callback to avoid re-entrancy and packet races.
2. **Multi-Server Topology (`MayakFabric` ↔ Proxy ↔ `MayakCreative`):**
   - Both servers run `lhtrk-access`, `lhtrk-afk`, `lhtrk-placeholders` (`creativeServerMode: true` on Creative).
   - `MayakCreative` does **NOT** run `lhtrk-admin`, `lhtrk-portals`, `lhtrk-milestones`, `lhtrk-profile`, `lhtrk-zones`, or `lhtrk-night-skipper`.
   - `ProxyBridge` communicates over `bungeecord:main` (`Forward ALL`) with a shared `proxySyncSecret` compared in constant time (`MessageDigest.isEqual`). Both servers **must** share the exact same `proxySyncSecret` in `config/lhtrk_access.json`.
   - On `MayakCreative`, `require-resource-pack=false` in `server.properties` avoids redundant resource-pack re-pushes during proxy server switching.
3. **Seamless Proxy Restart Hold (`RestartScheduler`):**
   - **Never** send `player.connection.disconnect(...)` in a loop before `server.halt(false)` or Pelican restart API call! The proxy's `[restart]` hold mechanism relies on an abrupt backend stop to hold players in a limbo bossbar and auto-reconnect them when the server comes back up.
4. **Cross-Server Proxy Portals (`LhtrkPortalsMod`):**
   - Before calling `ProxyBridge.sendConnect(player, server)`, `LhtrkPortalsMod` nudges the player's server-side position out of the portal box via packet-free `player.setPosRaw(...)`, skips applying `NAUSEA`, and defers `transferToProxyServer` to the next server tick (`server.execute(...)`). This prevents both return-portal loops and `PLAY`/`CONFIGURATION` packet desyncs.
5. **Mayak 100-Advancement Rule (`LhtrkAccessMod`):**
   - Enforced **only on events** (`JOIN`, `/sub`, `AFTER_RESPAWN`, `AFTER_PLAYER_CHANGE_LEVEL`) — never in a per-tick loop!
   - Before teleporting a subbed non-staff player out of `mayak:mayak`, `ADVANCEMENT_COUNT_CACHE` is invalidated and recomputed fresh so a player who just reached 100 advancements is never falsely kicked.
6. **Unified ActionBar HUD (`ActionBarBus`):**
   - Never call `player.displayClientMessage(..., true)` directly from any `lhtrk-*` module! Always publish through `ActionBarBus.set(player, channel, priority, component, ttlMs)` so restart timers (`100`), alerts (`90`), portal charge (`80`), zone entry (`60`), and sleep progress (`40`) compose cleanly (up to 2 channels separated by `│`) without overwriting each other.
7. **Profile Storage & Resource Pack Constraints:**
   - Profile files live in **`config/lhtrk_profiles/<uuid>.json`** (NOT `world/lhtrk_profiles/`). Raw 256×256 RGB avatars are stored separately in **`config/lhtrk_profiles/<uuid>.rgb`** to keep JSON tiny and fast.
   - Minecraft bitmap font glyphs have a **hard `256px` maximum height** (`height` in font JSON). Never exceed 256px in `resourcepack/assets/mayak/font/profile_ui.json`.
   - `ResourcePackIntegrityTest` verifies that every texture referenced by `default.json` and `profile_ui.json` exists and that spritesheet dimensions divide evenly by their `chars` grid. CI also fails if `mayak-resourcepack.zip` contains any Windows backslash (`\`) entry paths.
   - Always strip Unicode Private Use Area (`U+E000..U+F8FF`) from user-supplied text via `LhtrkText.stripPua(...)` so players cannot forge UI glyphs or icons in chat, bios, walls, or zone names.
8. **Zones v2 Buffer Invariant (`LhtrkZonesMod`):**
   - `bufferBlocksConflict` defaults to **`false`**: grey buffer/expansion rings render on BlueMap for visual planning, but do **not** block other zones from overlapping them.

---

## 6. Documentation Index

| Document | Contents |
| :--- | :--- |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | System overview, multi-server proxy topology, `ProxyBridge` protocol, `ActionBarBus`, disk/config layout |
| [docs/RESOURCEPACK.md](docs/RESOURCEPACK.md) | `pack_format 97`, font JSONs, full PUA glyph map, 6 profile themes, BACAP `uk_ua.json` |
| [docs/mods/lhtrk-core.md](docs/mods/lhtrk-core.md) | Shared JSON, permission, and text utilities (JiJ) |
| [docs/mods/lhtrk-access.md](docs/mods/lhtrk-access.md) | Roles, Guest sandbox, Mayak protection, `ProxyBridge`, `ActionBarBus`, `MediaStreamTracker` |
| [docs/mods/lhtrk-admin.md](docs/mods/lhtrk-admin.md) | Staff TP, `RestartScheduler`, `TestModeManager`, `ChatLogger`, Wither block, heightmaps |
| [docs/mods/lhtrk-afk.md](docs/mods/lhtrk-afk.md) | Auto-AFK, stat & advancement pause mixins, anti-push input detection |
| [docs/mods/lhtrk-milestones.md](docs/mods/lhtrk-milestones.md) | Every-50-advancements announcements & tiered sounds |
| [docs/mods/lhtrk-night-skipper.md](docs/mods/lhtrk-night-skipper.md) | Smooth adaptive night skip across Overworld + Mayak |
| [docs/mods/lhtrk-placeholders.md](docs/mods/lhtrk-placeholders.md) | 13 Placeholder API placeholders & `CrossServerTabManager` |
| [docs/mods/lhtrk-portals.md](docs/mods/lhtrk-portals.md) | Custom AABB portals, `ItemDisplay` tiles, protection mixins, entity & proxy transfers |
| [docs/mods/lhtrk-profile.md](docs/mods/lhtrk-profile.md) | Native Dialog UI v3, 6 themes, HD avatars, showcases, friends, DMs, `/msg` enforcement |
| [docs/mods/lhtrk-zones.md](docs/mods/lhtrk-zones.md) | Zones v2 (levels 0..3), sub-slots, self-renew, grants, leaderless `/coop`, BlueMap |
