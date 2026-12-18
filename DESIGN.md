# TwoPartyPDF — Design System

The app uses Material 3 with a custom light/dark palette, one spacing scale and one shape scale.
Everything is defined in resources so the UI stays consistent across the library, the sheets and the reader.

---

## 1. Colour tokens

Defined in `res/values/colors.xml` (light) and `res/values-night/colors.xml` (dark). The Material 3 theme
(`Theme.TWOPARTYPDF`) maps the brand tokens onto `colorPrimary`, `colorSurface`, `colorOnSurface`, … so
components pick up the right palette automatically.

| Token | Light | Dark | Used for |
| --- | --- | --- | --- |
| `brand_primary` | `#2563EB` | `#7CB0FF` | Primary actions, icons, active states |
| `brand_primary_dark` | `#1D4ED8` | `#A9C7FF` | Pressed / emphasised primary |
| `primary_container` | `#DBEAFE` | `#1E3A8A` | Tinted chips and selected rows |
| `on_primary_container` | `#1E3A8A` | `#DBEAFE` | Text on `primary_container` |
| `app_surface` | `#F8FAFC` | `#0B1220` | Window background |
| `surface` | `#FFFFFF` | `#111C2E` | Cards, sheets, bars |
| `surface_variant` | `#F1F5F9` | `#1B2942` | Secondary surfaces, empty states |
| `on_surface` | `#0F172A` | `#E8EEF7` | Primary text |
| `on_surface_variant` | `#475569` | `#A9B7CC` | Secondary text, subtitles |
| `outline` | `#CBD5E1` | `#3A4A63` | Borders, dividers |
| `outline_variant` | `#E2E8F0` | `#25334A` | Hairline separators |
| `danger` | `#DC2626` | `#FF8A8A` | Destructive actions |
| `danger_container` | `#FEF2F2` | `#3F1D1D` | Destructive row background |
| `accent_orange` / `accent_violet` / `accent_cyan` | `#C2410C` / `#6D28D9` / `#0E7490` | Wallpaper swatches |
| `soft_overlay` | `#CCFFFFFF` | `#B30B1220` | Reader chrome over a background |
| `reader_overlay` | `#66000000` | `#99000000` | Dimming layer behind the page |

Contrast rule: every text colour keeps at least 4.5:1 against the surface it sits on, in both palettes.

---

## 2. Spacing & shape

`res/values/dimens.xml` — a 4 dp scale, used everywhere instead of hard-coded numbers.

| Token | Value | Typical use |
| --- | --- | --- |
| `space_xs` / `space_sm` / `space_md` | 4 / 8 / 12 dp | Icon gaps, label padding |
| `space_lg` / `space_xl` / `space_xxl` | 16 / 24 / 32 dp | Card padding, section gaps |
| `screen_gutter` | 20 dp | Horizontal page margin |
| `radius_sm` / `radius_md` / `radius_lg` | 12 / 16 / 20 dp | Chips / cards / sheets |
| `touch_target` | 48 dp | Minimum tappable size for icon buttons |
| `icon_sm` / `icon_md` / `icon_lg` | 20 / 24 / 32 dp | Icon sizes |

---

## 3. Typography

- **Screen title** — 24 sp, bold.
- **Section header** — 13 sp, bold, letter-spaced, `on_surface_variant`.
- **Card title** — 16 sp, bold, `on_surface`.
- **Card subtitle / meta** — 13 sp, `on_surface_variant`.
- **Page chip** — 12 sp, medium, on a `primary_container` pill.

---

## 4. Components

| Component | Where | Rules |
| --- | --- | --- |
| Library card | `item_card.xml` | 16 dp radius, 1 dp `outline_variant` border, 12 dp padding, thumbnail 68×84 dp with a `surface_variant` placeholder. |
| Recent card | `item_recent_card.xml` | Same language, wider 76×96 dp thumbnail, page meta row. |
| Option row | `sheet_add_options.xml` | 72 dp min height, `bg_option_row` surface, ripple foreground, 24 dp leading icon. |
| Destructive row | `sheet_item_options.xml` | `bg_option_row_danger` with `danger_container` tint. |
| Page chip | `bg_pdf_page_chip.xml` | Pill, `primary_container`, 12 sp, shows `page / total`. |
| Icon button | `bg_icon_button.xml`, `bg_pdf_icon_button.xml` | 40–48 dp touch target, circular ripple, `icon_on_surface` glyph. |
| Wallpaper swatch | `sheet_background.xml` | 48 dp circle, 2 dp `outline` border, check glyph on the active one. |
| Empty state | `activity_main.xml` | Centred glyph + title + body + one primary CTA. |
| Cloud sheet | `sheet_cloud.xml` | Same option-row language as the add sheet; account row first, then the two actions. |

---

## 5. Screens & flow

1. **Library** — search field → "Recently Read" section → "Folders & Books" section → breadcrumbs.
   Tapping a folder navigates into it; tapping a PDF opens the reader.
2. **Sheets** — add (PDF / folder), item options (rename / delete / info), background & themes, cloud backup.
3. **Reader** — full-bleed background (image or video) → dimming overlay → PDF page → top chrome with
   title, page chip and back button. Progress is written on page change and on pause.
4. **Cloud backup** — cloud icon in the library header → sheet with account state → back up / restore.
   Restoring asks for confirmation first, because it replaces the library on the device.

Motion follows the Material defaults; sheets slide up, ripples are bounded to the touched row, and the
reader chrome fades with the system bars.

---

## 6. Rules of thumb

- 20 dp screen gutters, 16 dp inside cards, 8–12 dp between label and meta text.
- One accent colour per screen; destructive actions always use `danger`.
- Never rely on colour alone — destructive and selected states also change shape or show a glyph.
- Keep icon buttons at 48 dp, give every icon button a `contentDescription`.
- Light and dark must ship together: add a `values-night` variant whenever a colour changes.
