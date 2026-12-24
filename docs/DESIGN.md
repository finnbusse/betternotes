# BetterNotes – Design language: "Ink & paper"

Black ink on warm paper. The interface is nearly monochrome, built from real Material 3
Expressive components, and gets out of the way of the page. Colour is an event, not a texture.

**The reference is `DesignSpecimenTest`** (`app/src/test/.../DesignSpecimenTest.kt`): run
`scripts/gw :app:testDebugUnitTest --tests '*DesignSpecimenTest*'` and open
`app/build/outputs/roborazzi/design_specimen_{light,dark,accent}.png` (snapshots are checked in
under `docs/design/`). Every screen must look like it belongs next to that image. If your screenshot looks more colourful, heavier or busier than
the specimen, it is wrong.

## Principles

1. **Quiet by default.** Neutral surfaces, one primary action per screen, no decoration without a
   job. If an element can be removed without losing meaning, remove it.
2. **Content is the interface.** Pages, thumbnails and handwriting carry the screen. Chrome is
   small, floating and steps back while the pen is down.
3. **Soft geometry.** Large radii, pills and circles. No dividers, no outlined cards; separate
   with space and tone.
4. **Expressive where it helps.** Shape morph on press, springy toolbars, one serif line.
   Never bouncy or colourful for its own sake.
5. **Tablet first, adaptive always.** 11–13" landscape first; correct in portrait, split screen
   (half / one-third width) and on a phone.

## Colour – hard rules

The theme (`BetterNotesTheme`) provides paper-neutral surfaces that never take a hue, plus one
accent ("ink"): black by default, a deep tone of the wallpaper hue with dynamic colour, or a
user-chosen accent. Build every screen from **four surface levels** (`BnTheme`):

| Token | Use |
| --- | --- |
| `BnTheme.backdrop` | the window; also behind pages in the editor |
| `BnTheme.pane` (`BnPane`, radius 28dp) | large content areas on the backdrop |
| `BnTheme.card` / `BnTheme.cardSelected` | cards, rows, chips inside a pane; selected = neutral darker tone |
| `BnTheme.floating` (`BnFloatingSurface`) | toolbars, pills, popovers hovering above content |

- **`primary` (the ink colour) is reserved** for: the single main action of a screen (filled
  `Button`, FAB), the active tool / selected chip / selected toggle, switches and sliders.
  Nothing else.
- **Never** use `primaryContainer`, `secondaryContainer` or `tertiaryContainer` as the background
  of rows, cards, sheets or large areas. Selection is neutral (`cardSelected` + filled icon +
  emphasized label). No tinted icon circles, no pastel fills.
- Secondary actions are `FilledTonalButton`/tonal icon buttons (neutral), tertiary actions text
  buttons. At most one filled button per view.
- `tertiary` is the only "colourful" role: tiny accents such as a recording dot, a badge, an
  unsaved marker. `error` only for destructive confirmation.
- User-chosen colours (folders, tags, covers) come from `BnPalette.tone(index)`; show them as
  small marks (a 10dp dot, a 4dp spine, the folder icon tint) – not as big coloured cards.
- Ink and paper colours inside documents are data, not UI. Colour swatches always carry a 1dp
  ring (`outlineVariant`) so dark inks read on dark chrome and light inks on light chrome.
- Never hard-code a UI colour. Check light **and** dark.

## Typography

- UI: Google Sans Flex via `MaterialTheme.typography`. Emphasis is **semibold (600), never
  bold**. Screen titles `headlineSmallEmphasized`; section titles `titleMediumEmphasized`
  (`BnSectionHeader`); card titles `titleSmallEmphasized`; supporting text `bodySmall`/`bodyMedium`
  in `onSurfaceVariant`; buttons/chips/nav `labelLarge`.
- The serif (Newsreader, `BnTheme.type`) appears **at most once per view**: `heroSerif` for the
  greeting and big empty states, `headlineSerif` for sheet/dialog headlines, `titleSerif` for the
  wordmark and document titles on covers.
- Numbers that matter (page counter, timers, zoom): `BnTheme.type.numeral`.
- At most three text styles per card. Sentence case. German addresses the user with "du".

## Icons

Material Symbols Rounded, **weight 300**, through `BnIcon` / `BnIconButton`
(`scripts/icon <name>` adds `ms_<name>` and `ms_<name>_fill`). Outline by default; the `_fill`
variant only for the selected/active state. 22dp in 44dp targets, 18dp inside buttons and chips.
`onSurfaceVariant` for idle, `onSurface` for active/important.

## The kit (use it; do not re-invent)

`core/ui/components`: `BnPane`, `BnFloatingSurface`, `BnIconButton` (tooltip + content
description + press morph built in), `BnChip`, `BnSectionHeader`, `BnListGroup` + `BnListRow`
(segmented rows, 2dp gaps, 20dp outer radius), `EmptyState`, `BnIcon`; `core/ui`:
`PageThumbnail`, `DocumentThumbnail`.

Beyond the kit use the real Material 3 Expressive components (1.5.0): `HorizontalFloatingToolbar`
/ `VerticalFloatingToolbar`, `ButtonGroup` + `ToggleButton`, `SplitButtonLayout`,
`FloatingActionButtonMenu`, `WideNavigationRail` / `ShortNavigationBar`, `LoadingIndicator`,
wavy progress indicators, `MaterialShapes`, `Button(shapes = ButtonDefaults.shapes())`,
`ModalBottomSheet`, `TooltipBox`, `SearchBar`. Style them to the rules above (neutral
containers, ink for the active state) – their defaults are more colourful than our look.

Rules:
- Every icon-only control has a tooltip and content description (`BnIconButton` does it).
- Touch targets ≥ 44dp (48dp on phones); pills 44–56dp high.
- Prefer bottom sheets and anchored popovers over dialogs; dialogs only for confirmation and
  short text input. Sheets, menus and popovers: radius 28dp, `BnTheme.floating`/`pane` fill.
- Lists never have dividers; group with `BnListGroup`.
- Cards: `BnTheme.card`, radius 20dp, 10–12dp inner padding, no border, no shadow. Thumbnails
  inside: radius 12dp, the page's own paper colour, 1dp soft shadow.
- Floating chrome: `BnFloatingSurface` only (white/charcoal, hairline edge, soft wide shadow).
- Empty states: `EmptyState` (icon, serif headline, one sentence, one action).
- Loading: nothing for the first 300ms, then `LoadingIndicator`; long tasks get a wavy progress
  indicator with a plain-language label.

## Motion

- `MaterialTheme.motionScheme` everywhere: `…SpatialSpec()` (springs) for position/size/shape,
  `…EffectsSpec()` for alpha/colour. No linear tweens, no fixed-duration fades.
- Pressed states morph shape (comes with the `shapes` parameters).
- Things appear from where they were triggered (popover grows out of its button); things that
  move stay continuous (`animateItem`, `animateContentSize`, shared bounds for card → editor
  where feasible).
- Draggable chrome follows the finger 1:1 and settles with a spring; snap targets tick
  (`LocalHapticFeedback`).
- While a stroke is in progress nothing moves or fades in the writer's line of sight.

## Layout

- Edge to edge; respect `WindowInsets.safeDrawing` (bars, cutout, gestures, IME).
- Width classes: compact < 600dp → bottom bar, single pane; medium 600–839dp → collapsed rail;
  expanded ≥ 840dp → navigation column directly on the backdrop + pane (as in the specimen).
- Window gutter 16dp (8dp compact); pane content padding 32dp horizontal / 28dp top (16dp
  compact); gaps between cards 12dp, between sections 20–24dp. Everything on a 4dp grid.
- Grids are adaptive (`GridCells.Adaptive`), never fixed counts. Text-only content ≤ 720dp wide.
- Whitespace is a feature: when in doubt, remove an element rather than shrink the gaps.

## Editor specifics

- The page floats on the backdrop with a soft shadow; nothing overlaps it permanently except
  small floating pills at the edges (see the specimen's toolbar).
- One floating tool pill: tools as `BnIconButton`s, the active one filled with ink; a hairline
  separator, then colour swatches (selected swatch gets a ring) and width dots. Draggable,
  docks to bottom/top (horizontal) or the sides (vertical), collapsible.
- Top-left pill: back + title + tabs. Top-right pill: undo/redo + overflow. Bottom corner pill:
  page indicator / zoom. Separate small `BnFloatingSurface`s – never a full-width app bar.
- Selection shows a contextual pill right above/below the selection bounds.
- When the pen touches down, secondary chrome dims; it returns on pen-up without jumping.

## Widgets

- A widget is a piece of paper on the home screen, not a box with a header. No app name, no logo, no
  headline, nothing that explains the obvious. The user's own page carries it.
- The surfaces are those of the app (`res/values/colors_widget.xml`, light and `-night`: the launcher
  decides). Ink, or the accent chosen in the app, for the one main action; never a coloured
  container.
- Corners are concentric: the outer radius is the system's (`widget_radius`), what lies inside has
  the outer radius minus its distance to the edge. A cover on a shelf is never rounder than a
  quarter of its width.
- One notebook: its last page fills the widget, with the spine in the colour of the notebook and a
  paper label (title, page, "+" for a fresh page). Too small for a label, the page stands alone
  or the words do; whiteboards are shown whole and have no "+". A small page begins a little lower,
  its paper going on above it, so that no round corner cuts into its first line.
- Shelves: covers in the shape of a page, the name beneath, or beside when there is height for only
  one line of them. As many as fit without getting small, never stretched.
- Quick access: the tool pill of the editor. The new notebook is filled with ink; what does not fit
  goes in the order whiteboard, search, import.
- Every size gets a layout made for it. If something would be cut, floating in emptiness or below
  48dp, it is left out instead.
- Only what stays true: the page, not "2 hours ago".
- The press feedback has the shape of what is pressed. TalkBack hears the notebook and the page, and
  "New page in …" on the "+".
- An empty widget says in one line how it fills, and does it on a tap.

## Review checklist (run it on your screenshots before calling a screen done)

- Put your screenshot next to the specimen. Same calm? Same weights? Same amount of colour
  (almost none)?
- Exactly one filled/ink element that marks the main action or active state?
- Any coloured container, tinted icon circle, divider, outline or bold text? Remove it.
- Paddings on the 4dp grid and aligned across cards? Anything cramped or orphaned?
- Light **and** dark intentional? User colours still subtle?
- Works at 640dp and 412dp width and with long German words?
