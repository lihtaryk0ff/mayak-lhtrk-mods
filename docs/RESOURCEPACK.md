# Server Resource Pack (`resourcepack/`)

The bundled server resource pack provides all custom HUD sprites, TAB logo, animated portal model, Profile Dialog UI v3 themes/fonts/icons/HD-avatar masks, and full Ukrainian localization for BlazeandCave's Advancements Pack (BACAP).

---

## 1. Packaging & Format

- **Metadata (`resourcepack/pack.mcmeta`):**
  - `min_format: [97, 0]`, `max_format: [9999, 0]` (Minecraft `26.3`).
  - Description: `"§d✦ §bМАЯК §7by §dLHTRK sndct"`.
- **Build task (`packageResourcePack` in `build.gradle`):**
  - Deterministically walks `resourcepack/` in sorted path order, normalizes all entry separators to forward slashes (`/`), compresses with `Deflater.BEST_COMPRESSION`, writes `build/mods/mayak-resourcepack.zip`, and emits lowercase hex SHA-1 to `build/mods/mayak-resourcepack.zip.sha1`.
- **CI & Test Guardrails:**
  - `ResourcePackIntegrityTest` (`lhtrk-placeholders`) validates that every bitmap texture referenced in `assets/minecraft/font/default.json` and `assets/mayak/font/profile_ui.json` exists on disk and that its PNG width/height divide evenly by the declared `chars` grid.
  - `.github/workflows/build.yml` fails if `mayak-resourcepack.zip` fails `unzip -t`, misses `pack.mcmeta` or key font JSONs, or contains any backslash (`\`) path entries.
- **Hard Minecraft Engine Constraint:**
  - Bitmap font glyph `height` MUST NOT exceed **`256` pixels**; textures taller than 256px will fail to load or distort in the client font atlas.

---

## 2. Directory Layout

```text
resourcepack/
├── pack.mcmeta
├── pack.png
└── assets/
    ├── minecraft/
    │   ├── font/default.json           # Logo, HUD icons, binary space shifts
    │   └── lang/uk_ua.json             # 3,633 BACAP Ukrainian translations
    └── mayak/
        ├── font/
        │   ├── profile_ui.json         # Main Profile Dialog UI font (153 providers)
        │   ├── header.json             # 12px bold sans header font
        │   ├── title.json              # 15px bold sans title font
        │   ├── book_header.json        # 12px serif/book header font
        │   ├── book_title.json         # 15px serif/book title font
        │   ├── wall_text.json          # Compact wall body text font
        │   ├── wall_header.json        # Compact sans wall header font
        │   └── wall_book_header.json   # Compact book wall header font
        ├── items/mayak_portal.json     # 26.3 item definition for portal visual
        ├── models/item/mayak_portal.json
        └── textures/
            ├── item/mayak_portal.png(.mcmeta)  # 32-frame animated cyan portal tile
            └── font/                   # 31 PNG textures & theme atlases
```

---

## 3. PUA Codepoint & Font Map

> **Security invariant:** User-supplied text (chat, commands, bios, walls, zone names) is stripped of `U+E000..U+F8FF` via `LhtrkText.stripPua(...)` and `LhtrkAdminMod` so players cannot spoof icons or UI frames.

### `minecraft:default` (`assets/minecraft/font/default.json`)
| Codepoint / Chars | Texture / Type | Metrics | Purpose |
| :--- | :--- | :--- | :--- |
| `U+E001` | `mayak:font/logo.png` | `h=90, a=10` | TAB header Mayak logo |
| `☀ ☘ ♨ ✧ ❖ ✦ ▶ ◉ ◇ ☾ ⚠ ⌚ ✎ ✶` | `mayak:font/icons_hud.png` | `h=10, a=8` | 14 HUD/world/role/status icons (Mayak, Overworld, Nether, End, Moder, Player, Media, Media LIVE, Guest, AFK, TestMode, Clock, Creative, Player-with-Bio) |
| `U+E003`, `U+E004` | `space` | `-8`, `-168` | Negative layout offsets |
| `U+E120..U+E127` | `space` | `+1, +2, +4, +8, +16, +32, +64, +128` | Binary positive pixel-shift glyphs |
| `U+E130..U+E138` | `space` | `-1, -2, -4, -8, -16, -32, -64, -128, -256` | Binary negative pixel-shift glyphs |

### `mayak:profile_ui` (`assets/mayak/font/profile_ui.json`)
| Range | Texture | Metrics | Purpose |
| :--- | :--- | :--- | :--- |
| `U+E140..U+E17A` | `atlas_icons_small.png` | `h=10, a=8` | 34 small UI/action/theme/region icons (includes `U+E14E` region icon, `U+E16A..U+E16F` 6 theme icons) |
| `U+E15A` | `px_bar.png` | `h=6, a=6` | 1×5 progress bar segment |
| `U+E15B..U+E15F` | `atlas_showcase_frames.png` | `h=32, a=23` | 4 showcase frames (Task, Goal, Challenge, Ornate Badge) |
| `U+E160..U+E169` | `atlas_badges.png` | `h=22, a=18` | 10 custom badge pixel-art icons |
| `U+E170..U+E17C` | `atlas_icons_header.png` | `h=13, a=10` | 10 section header icons |
| `U+E178` | `icon_p_profile.png` | `h=16, a=12` | Profile dialog title icon |
| `U+E180..U+E23F` | Theme window/card/button atlases | varies (`<=256px`) | 6 profile themes (base offsets below) |
| `U+E300..U+EA7F` | `px_2x2_masks.png` | `h=1, a=-3` | 1,920 2×2 subpixel bitmask glyphs across 128 vertical offsets for HD avatars |
| `U+EB00..U+EFA9` | `item_atlas.png` | `h=22, a=18` | 1,194 Minecraft item icons for advancement & badge showcases |

---

## 4. Profile Themes & Texture Atlases

Each theme has a reserved `0x20`-glyph block starting at `glyphBase`:

| Theme ID | Display Name | Icon Glyph | `glyphBase` | Window Atlas Pair | Header Fonts |
| :--- | :--- | :---: | :---: | :--- | :--- |
| `dark` | **Маяк Ніч** | `U+E16A` | `U+E1A0` | `atlas_win_main_top/bottom.png` | `mayak:header` / `title` / `wall_header` |
| `mayak_light` | **Маяк Шовк** | `U+E16B` | `U+E220` | `atlas_win_main_top/bottom.png` | `mayak:header` / `title` / `wall_header` |
| `light` | **Шовк** | `U+E16C` | `U+E180` | `atlas_win_main_top/bottom.png` | `mayak:header` / `title` / `wall_header` |
| `midnight` | **Ніч** | `U+E16D` | `U+E1E0` | `atlas_win_midnight_top/bottom.png` | `mayak:header` / `title` / `wall_header` |
| `book` | **РП сувій** | `U+E16E` | `U+E1C0` | `atlas_win_book_top/bottom.png` | `mayak:book_header` / `book_title` / `wall_book_header` |
| `grimoire` | **РП аметист** | `U+E16F` | `U+E200` | `atlas_win_grimoire_top/bottom.png` | `mayak:book_header` / `book_title` / `wall_book_header` |

Shared 6-theme card & button atlases (`assets/mayak/textures/font/`):
- Cards: `atlas_card_info.png`, `atlas_card_bio.png`, `atlas_card_showcase.png`, `atlas_card_wall.png`, `atlas_card_rpbio.png`, `atlas_card_list.png`, `atlas_card_dm.png`
- Buttons: `atlas_btn_wide.png` (`189px`), `atlas_btn_compact.png` (`150px`)

---

## 5. Portal Item Model & BACAP Localization

- **Animated Portal (`mayak:mayak_portal`):** `LhtrkPortalsMod` spawns `Display.ItemDisplay` entities holding a cyan stained glass pane with `DataComponents.ITEM_MODEL = mayak:mayak_portal`, pointing to `assets/mayak/textures/item/mayak_portal.png` (32-frame `.mcmeta` animation) rendered with a flat unshaded model.
- **BACAP Ukrainian Translation (`assets/minecraft/lang/uk_ua.json`):** Contains `3,633` entries translating BlazeandCave's Advancements Pack titles, descriptions, and scoreboard strings into Ukrainian.
