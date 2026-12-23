# `lhtrk-profile` — Native Dialog UI v3 Profiles, HD Avatars, Friends & DMs

- **Mod ID:** `lhtrk_profile`
- **Source:** `mods/lhtrk-profile/src/main/java/lhtrk_sndct/profile/`
- **Dependencies:** `lhtrk-core` (JiJ), `lhtrk-access`, `sgui` (`2.2.1+26.3`), `fabric-api`, optional soft-dependency on `lhtrk_zones` (`MayakZonesAPI`).
- **Deployed on:** `MayakFabric` only.

---

## 1. Classes & Mixins

| File | Responsibility |
| :--- | :--- |
| `LhtrkProfileMod.java` | Lifecycle hooks, join stats snapshot + async skin avatar generation + unread DM chime notification, command registration (`/профіль`, `/п`, `/profile`, `/p`, extended commands, `/badge`). |
| `ProfileStorage.java` | Thread-safe persistence & caches for `config/lhtrk_profiles/<uuid>.json`, `<uuid>.rgb`, `index.json`, `dms/*.json`, and `config/lhtrk_profile_badges.json`. Debounces stats snapshots (`10s`). |
| `AvatarManager.java` | Downloads HTTPS (or `textures.minecraft.net`) images with SSRF protection (`isSafeRemoteAddress`, max 5 MB), center-crops & 2× supersamples to 256×256 RGB, median-cut quantizes (`128` colors full / `48` colors mini), renders 112×112 & 20×20 PUA bitmap layers (`U+E300..U+EA7F`). |
| `ProfileDialog.java` | Server-side Vanilla Dialog UI v3 renderer & click-action dispatcher (`namespace = lhtrk_profile`): main card, edit/settings, 6 themes, 24 accents, bold/regular header toggle, 26 stats + 5 pinned, 5-slot showcases, RP bio, 4-row wall preview + paginated wall, friends, DM inbox/chat with live refresh, `mirrorChatMsgToDm`. |
| `ZonesBridge.java` | Soft-dependency wrapper around `MayakZonesAPI` displaying player's region, level (`Р.0..3`), purpose, and coop on the profile card (`\uE14E` icon). |

### Mixins (`lhtrk_profile.mixins.json`)
| Mixin | Target | Purpose |
| :--- | :--- | :--- |
| `ServerCommonPacketListenerMixin` | `ServerCommonPacketListenerImpl#handleCustomClickAction` (`HEAD`) | Intercepts `lhtrk_profile:*` custom click actions from Dialog UI buttons, marshals to server thread, dispatches to `ProfileDialog.handleAction`. |
| `MsgCommandMixin` | `MsgCommand#sendMessage` (`HEAD`) | Enforces mutual friendship for player-to-player `/msg` (if not friends, shows clickable `[Відкрити профіль]`); mirrors allowed whispers into Profile DM history and live-refreshes open DM dialogs. |

---

## 2. Themes, Fonts & Customization

- **6 Themes:**
  1. `dark` — **Маяк Ніч** (`\uE16A`, `glyphBase = \uE1A0`)
  2. `mayak_light` — **Маяк Шовк** (`\uE16B`, `glyphBase = \uE220`)
  3. `light` — **Шовк** (`\uE16C`, `glyphBase = \uE180`)
  4. `midnight` — **Ніч** (`\uE16D`, `glyphBase = \uE1E0`)
  5. `book` — **РП сувій** (`\uE16E`, `glyphBase = \uE1C0`)
  6. `grimoire` — **РП аметист** (`\uE16F`, `glyphBase = \uE200`)
- **Header Weight Toggle:** `boldHeaders` (default `true`, switchable in Edit Profile between `Жирний` and `Звичайний`).
- **24 Accents:** 18 solid hex colors (default `#EF7FAA`) + 6 multi-stop gradients (`grad:#...-#...`).
- **Bio & RP Bio:** Short bio on main card + up to 800-char RP biography; saving non-empty RP bio notifies `ProxyBridge.setCustomBio(uuid, true)` to switch the player's TAB badge to the green `✶` icon.

---

## 3. Commands & Extended Commands Toggle

- **Always enabled (all players):** `/профіль [target]`, `/п [target]`, `/profile [target]`, `/p [target]`.
- **Extended Commands (`ProfileData.extendedCommands`, default `false`):**
  - Toggled inside **Редагувати профіль** (immediately calls `server.getCommands().sendCommands(viewer)`).
  - When enabled, exposes `/p avatar|theme|bio|wall|showcases|friends|dm` (and Ukrainian aliases) plus standalone `/друзі` (`/friends`), `/вітрини`, `/пп` (`/повідомлення`).
- **Staff (`hasStaffAccess`):** `/p title|титул <target> <text>`, `/p clearbio|очиститибіо <target>`, `/badge` (`/бейдж`) `list|reload|give|take`.

---

## 4. Data Files & Unit Tests

- `config/lhtrk_profiles/<uuid>.json` — Profile data (excludes raw `avatarPixels`), wall (max 21 comments, 24h cooldown per target, deleted by timestamp), friends, showcases, stats snapshot (26 stats).
- `config/lhtrk_profiles/<uuid>.rgb` — Raw 256×256×3 RGB avatar pixels.
- `config/lhtrk_profiles/index.json` — Offline-capable UUID↔name autocomplete index.
- `config/lhtrk_profiles/dms/<minUuid>_<maxUuid>.json` — Mutual-friend DM thread (max 60 messages, 4 per page).
- `config/lhtrk_profile_badges.json` — Badge registry (10 defaults mapped to `\uE160..\uE169`).
- **Unit tests:** `ProfileDialogFontTest`, `ProfileStorageCacheTest`.
