# `lhtrk-access` — Roles, Guest Sandbox, Mayak Protection, ProxyBridge & ActionBarBus

- **Mod ID:** `lhtrk_access`
- **Source:** `mods/lhtrk-access/src/main/java/lhtrk_sndct/access/`
- **Dependencies:** `lhtrk-core` (JiJ), `fabric-api`.
- **Deployed on:** Both `MayakFabric` (`creativeServerMode = false`) and `MayakCreative` (`creativeServerMode = true`).

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkAccessMod.java` | Main `ModInitializer`: role whitelists (O(1) lock-free UUID/name snapshots), Guest sandbox, Mayak 100-advancement enforcement, Mayak elytra ban, cross-server chat forwarding, `/creative` & `/survival` transfers, all staff role commands. |
| `ProxyBridge.java` | `bungeecord:main` plugin messaging bridge (`Connect`, `Forward ALL`) for `lhtrk:tab_sync`, `lhtrk:acl_sync`, `lhtrk:chat_sync`, `lhtrk:meta_sync`, plus persistent `config/lhtrk_sync_cache.json`. |
| `ActionBarBus.java` | Priority-based ActionBar multiplexer (top 2 channels separated by `│`, keepalive every 1s). |
| `MediaStreamTracker.java` | Async Twitch (Helix OAuth or GQL fallback) & YouTube (`/live` page) stream poller with 30-min re-announce cooldown. |

### Mixins (`lhtrk_access.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `ItemEntityMixin` | `ItemEntity#playerTouch` (`HEAD`) | Blocks Guests from picking up dropped items without altering pickup delay for nearby Players. |
| `ExperienceOrbMixin` | `ExperienceOrb#playerTouch` (`HEAD`) | Blocks Guests from picking up XP orbs. |
| `FarmlandBlockMixin` | `FarmlandBlock#fallOn` (`HEAD`) | Prevents Guests from trampling farmland. |
| `PlayerTargetMixin` | `Player#canBeSeenAsEnemy` (`HEAD`) | Returns `false` for Guests so mobs ignore them. |
| `MobTargetMixin` | `Mob#setTarget` (`HEAD`) | Prevents mobs from targeting Guests. |
| `PlayerElytraMixin` | `Player#canGlide`, `Player#tryToStartFallFlying` (`HEAD`) | Disables survival elytra flight in `mayak:mayak`, stops fall-flying, resyncs motion, shows warning. |
| `GuestAdvancementsMixin` | `PlayerAdvancements#award` (`HEAD`) | Blocks Guests from earning advancements except root tab advancements (`parent().isEmpty() && display().isPresent()`) so Guests can open `L` and view advancement trees. |

---

## 2. Core Mechanics & Invariants

- **Role Hierarchy:** `Moder` (`moder.json`) > `Media` (`media.json`) > `Player` (`subscribers.json`) > `Guest` (default). `isFullPlayer(p)` returns `true` for OPs (when not simulating `guest` in test mode) as well as `isSubscriber || isMedia || isModer`. During test mode, `setTestModeRoleOverride` allows simulating `guest`, `sub`, `media`, or `moder`.
- **UUID-Bound Security:** Once an entry has a bound UUID, `syncListOnJoin` matches strictly by UUID (never hijacks another player's role on name change). Only Console/OP can demote a Moder via `/unsub` or `/unmoder`.
- **Guest Sandbox (`mayak:mayak`):**
  - Enforced Adventure mode + hidden `MINING_FATIGUE` V, full hunger/saturation/air, damage immunity (except `GENERIC_KILL` and `/k`), mob pacification (`24` blocks) and creeper defuse (`7` blocks) every 10 ticks.
  - Can open doors (`BlockTags.DOORS`), cannot break/place/interact with blocks, items, or entities.
  - Leaving `mayak:mayak` triggers a 5-second (`outsideMayakSeconds`) return to Mayak spawn.
  - Periodic clickable Discord application reminder every `guestReminderIntervalSeconds` (default `300s`).
- **Mayak 100-Advancement Rule (`mayakMinAdvancements = 100`):**
  - Enforced **event-only** (zero tick overhead) on `JOIN`, `/sub`, `AFTER_RESPAWN`, and `ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL` (deferred via `srv.execute`).
  - Applies to all subbed non-staff (`!isOp && !isModer`) survival/adventure players in `mayak:mayak`.
  - Invalidates `ADVANCEMENT_COUNT_CACHE` and recomputes fresh count before teleporting to Overworld spawn so players who just hit 100 advancements are never falsely moved.
- **Creative Server Access (`canTransferToCreative`):**
  - Requires `isFullPlayer`, `>= creativeMinAdvancements` (`150`), zone/coop membership (`creativeZoneCheck` callback from `lhtrk-zones`), and `creativeDamageCooldownSeconds` (`60s`) since last combat damage (`isCombatDamage`).
  - Staff bypass applies unless the player is in Test Mode (`isInTestMode`), allowing staff to test real restrictions.
  - Flushes local advancements & playtime via `ProxyBridge.broadcastMetaSync` immediately before `ProxyBridge.sendConnect`.

---

## 3. Commands & Permissions

| Command & Aliases | Permission | Behavior |
| :--- | :--- | :--- |
| `/sub <player>` | Staff (OP/Moder) | Grants Player (`subscribers.json`), sets Survival, removes fatigue, syncs ACL to Creative, teleports to Overworld if `< mayakMinAdvancements`. |
| `/unsub <player>` | Staff (OP only for Moders) | Revokes Player & Media (and Moder if OP/Console), enforces Guest Adventure + fatigue, syncs ACL. |
| `/sublist` (`/sl`), `/subreload` (`/sr`) | Staff | Lists `subscribers.json` / reloads all 3 whitelists & updates online players. |
| `/media <p>` (`/md`), `/unmedia <p>` (`/unmd`), `/medialist` (`/ml`) | Staff | Manages `media.json`. |
| `/media link <p> <twitch\|youtube> <ch>`, `/media unlink <p> <platform>` | Staff | Links/unlinks validated Twitch/YouTube channel for live tracking. |
| `/stream <twitch\|youtube> <ch>`, `/stream off <platform>` | Media or OP | Self-service stream channel linking (auto-adds OP to `media.json` on first link). |
| `/moder <p>` (`/mod`), `/unmoder <p>` (`/unmod`), `/moderlist` (`/modlist`) | OP / Console | Manages `moder.json`. |
| `/k <target>` | Staff | Force-kills target bypassing Guest invulnerability. |
| `/stuck` | Guests or OP | Teleports back to Mayak spawn (`stuckCooldownSeconds = 600`, bypassed for OP). |
| `/creative` (`/креатив`, `/cr`) | OP or Test Mode | Transfers to `creativeTargetServer` (OP outside test mode bypasses checks; normal players use the Creative portal). |
| `/survival` (`/основа`, `/маяк`, `/hub`, `/виживання`, `/назад`) | Creative server, OP, or Test Mode | Returns player to `survivalTargetServer`. |

---

## 4. Configuration & Data Files

- **Server root:** `subscribers.json`, `media.json`, `moder.json` (arrays of `{ uuid, name, created, source, twitch, youtube }`).
- **`config/lhtrk_mayak.json`:** `{ x: -37.33, y: 71.0, z: 34.94 }`.
- **`config/lhtrk_sync_cache.json`:** Persisted cross-server `advancements`, `survivalPlaytimeTicks`, `creativePlaytimeTicks`, `customBio`.
- **`config/lhtrk_access.json`** (`AccessConfig`):
  - Guest & Mayak: `discordUrl`, `outsideMayakSeconds` (`5`), `stuckCooldownSeconds` (`600`), `mobPacifyRadius` (`24.0`), `creeperPacifyRadius` (`7.0`), `guestReminderIntervalSeconds` (`300`), `mayakMinAdvancements` (`100`).
  - Streams: `streamCheckEnabled` (`true`), `streamCheckIntervalSeconds` (`60`), `twitchClientId`, `twitchClientSecret`.
  - Proxy & Creative: `creativeServerMode` (`false`), `proxySyncSecret` (`""`), `crossServerChat` (`true`), `proxyServerName` (`"mayak"`), `creativeTargetServer` (`"creative"`), `survivalTargetServer` (`"mayak"`), `creativeDamageCooldownSeconds` (`60`), `creativeMinAdvancements` (`150`), `creativeRequireZoneOrCoop` (`true`).
  - Customizable Ukrainian messages: `msgGuestWarningPrefix`, `msgDiscordLabel`, `msgDiscordHover`, `msgGuestReminderPrefix`, `msgGuestReminderLabel`, `msgOutsideMayak`, `msgStuckSuccess`, `msgSubGranted`, `msgUnsubRevoked`, `msgMediaGranted`, `msgMediaRevoked`, `msgModerGranted`, `msgModerRevoked`, `msgElytraDenied`, `msgStreamLivePrefix`, `msgStreamLiveBody`, `msgStreamOpenLabel`, `msgMayakAdvancementsRequired`, `msgCreativeNoAccess`, `msgCreativeCombatWait`, `msgCreativeTeleport`, `msgSurvivalTeleport`, `msgCreativeKickGuest`.

---

## 5. Unit Tests
- `ActionBarBusTest` — Priority ordering, 2-channel cap, `"  │  "` separator, expiry.
- `CombatDamageTest` — Hostile vs environmental damage type classification.
- `ProxyBridgeTest` — Secret validation, remote player clamping & PUA rejection, chat sanitization, anti-loop, tab advancement cache.
