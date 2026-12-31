# `lhtrk-portals` — Custom Portals, Protection & Cross-Server Transfers

- **Mod ID:** `lhtrk_portals`
- **Source:** `mods/lhtrk-portals/src/main/java/lhtrk_sndct/portals/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `fabric-api`.
- **Deployed on:** `MayakFabric` only.

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkPortalsMod.java` | Coordinate/box AABB portals, charge-up & `ActionBarBus` progress bar, entity/companion transport, cross-server proxy portals, anti-grief protection, animated `ItemDisplay` portal surface tiles, `/portal` (`/pt`) commands. |
| `PortalChunks.java` | Pure floor-division chunk math (`chunkCoord`, `chunkSpan`) ensuring visual sync only runs when all overlapped chunks (+4-block radius) are loaded. |

### Mixins (`lhtrk_portals.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `ServerExplosionMixin` | `ServerExplosion#interactWithBlocks` (`HEAD`) | Strips protected portal blocks from TNT/Wither/creeper/crystal explosion lists. |
| `PistonStructureResolverMixin` | `PistonStructureResolver#resolve` (`RETURN`) | Cancels piston push/pull if any moved, destination, or destroyed block is protected. |
| `FlowingFluidMixin` | `FlowingFluid#spreadTo` (`HEAD`) | Prevents water/lava from flowing into protected portal zones. |
| `DispenserBlockMixin` | `DispenserBlock#dispenseFrom` (`HEAD`) | Cancels dispensing into or from protected portal zones. |
| *(Unregistered)* `BucketItemMixin` | `BucketItem#emptyContents` | Kept in source, not registered in `lhtrk_portals.mixins.json` (player buckets are blocked by `UseBlockCallback` + `isGriefItem`; dispensers by `DispenserBlockMixin`). |

---

## 2. Key Mechanics

- **Charge-Up & Cooldown:** Checked every 2 ticks; `PORTAL_COOLDOWN_MS = 3000ms` (+`2000ms` join grace cooldown). Shows 10-segment progress on `ActionBarBus` (`CH_PORTAL`, prio `80`), plays `PORTAL_TRIGGER`, applies hidden Nausea (local portals only).
- **Access Requirements:** Supports `requirePlayer` (blocks Guests) and `requiredAdvancements` (e.g. `mayak` portal set to `100`, cached 5s per player). Respects `LhtrkAccessMod.shouldCheckPortalLevel(player)` (OPs outside test mode and test-mode sessions with default-OFF portal check bypass advancement gates) and reads `LhtrkAccessMod.getEffectiveAdvancementsCount` while in test mode. Exposes `clearCooldown(UUID)` for test-mode GUI resets.
- **Entity & Companion Transfers (`allowEntities = true`, local portals only):**
  - Mounted players bring their vehicle/mount (if no boss passengers).
  - Leashed non-boss mobs (re-leashed on arrival) and non-sitting owned `TamableAnimal`s within 12 blocks follow the player.
  - Standalone vehicles (without boss passengers) and non-boss non-hostile/tamable mobs inside the portal box transfer automatically. Bosses (`WitherBoss`, `EnderDragon`, `Warden`) are always blocked.
- **Cross-Server Proxy Portals (`targetProxyServer != null`):**
  - If `targetProxyServer` is `"creative"`, validates `LhtrkAccessMod.canTransferToCreative` (`150+` advancements, zone/coop, 60s combat cooldown).
  - Skips Nausea, nudges server-side position out of the portal box via packet-free `player.setPosRaw(...)` (to `targetX/Y/Z` or 2.5 blocks out along thinner axis + 180° yaw), and defers `LhtrkAccessMod.transferToProxyServer` to the next server tick (`server.execute`) to prevent return loops and proxy packet desyncs.
- **Visual Surface (`mayak:mayak_portal`):** Spawns tiled `Display.ItemDisplay` entities (max 12×12) tagged `lhtrk_portal_visual:<name>`. Orphaned displays are auto-discarded on `ENTITY_LOAD`.

---

## 3. Commands (`/portal` or `/pt`, Staff only)

`pos1`, `pos2`, `box <name>`, `setbox <name>`, `create <name> [radius]`, `target <name>`, `server <name> <creative|mayak|clear>`, `color <name> <hex>`, `guest <name> <bool>`, `protect <name> <radius:0..16>`, `req <name> <count>`, `entities <name> <bool>`, `delay <name> <sec:0..10>`, `surface <name> <bool>`, `sync`, `remove <name>`, `cleanup [radius]`, `list`, `reload`.

---

## 4. Config & Tests

- **`config/lhtrk_portals.json`:** `msgTeleported`, `msgGuestDenied`, `msgProtected`, `msgAdvancementsDenied`, `defaultDelayTicks` (`50`), `entityCooldownMs` (`3000`), `portals[]` (`name`, `sourceDim`, `min/max X/Y/Z`, `targetDim`, `targetProxyServer`, `targetX/Y/Z/Yaw/Pitch`, `particleColor`, `requirePlayer`, `showParticles`, `protectRadius`, `requiredAdvancements`, `allowEntities`, `delayTicks`, `showSurface`).
- **Unit tests:** `PortalChunksTest` — verifies negative/positive floor-division chunk spans across chunk boundaries.
