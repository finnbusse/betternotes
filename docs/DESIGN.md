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
  Nothing else. A choice between equal options (theme, pen feel, template) is neutral like every
  other selection (`ChromeDefaults.wellSelectedColor`).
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

One icon means one thing everywhere: `ms_library_add` duplicate, `ms_content_copy` copy to the
clipboard, `ms_more_vert` further actions, `ms_ios_share` share.

**The app icon** is b and n written in one stroke: ink on paper, the paper for the background
layer, the stroke alone as the monochrome layer.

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
- Menus are `LibraryPopover` / `PopoverMenu` with `BnListGroup`s. What is needed in a lesson stands
  on the first level; rare things sit behind one row. Deleting comes last and in `error`; what
  cannot be taken back asks first. What can never work on this device is left out, not greyed out.
- Sheets start with `SheetHeader` or `LibrarySheet`; their content begins under the title, at 24dp.
  A level inside a sheet has its back arrow in the header (`onBack`) and a `BackHandler`. Title and
  actions fit at 360dp in German, else the actions are icon buttons.
- The button that ends or confirms something never lies in a row that scrolls.
- `widthIn(max = …)` has no effect after `fillMax…`: `wrapContentWidth`, then `widthIn`, then
  `fillMaxWidth`.
- The same task has the same component everywhere, and nothing looks like a button or a switch that
  is none.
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
- A gesture without a visible button (long press, pull, drag) answers with exactly one tick.
- While a stroke is in progress nothing moves or fades in the writer's line of sight.

## Layout

- Edge to edge; respect `WindowInsets.safeDrawing` (bars, cutout, gestures, IME).
- Width classes: compact < 600dp → bottom bar, single pane; medium 600–839dp → collapsed rail;
  expanded ≥ 840dp → navigation column directly on the backdrop + pane (as in the specimen).
- Window gutter 16dp (8dp compact); pane content padding 32dp horizontal / 28dp top (16dp
  compact); gaps between cards 12dp, between sections 20–24dp. Everything on a 4dp grid.
- Grids are adaptive (`GridCells.Adaptive`), never fixed counts. Text-only content ≤ 720dp wide.
- Whitespace is a feature: when in doubt, remove an element rather than shrink the gaps.

## Library

- The header has the title at the start and round `HeaderButton`s: navigation (medium and compact),
  search, options (⋮). Sorting, filters and the view live in the options menu, not in the header.
- Folders lie among the notebooks: the same cell, the same place for name and line below, a folder
  made of paper instead of a cover, with the first notebooks looking out. Folders come first.
- A long press lifts a notebook or a folder; it can be dropped on a folder, on a step of the path or
  on "Notizen" to go one level up. The target grows, whatever cannot take it stays still.
- Pinned notebooks come first where they are anyway ("Weiterarbeiten", their folder) and carry the
  pin. There is no section of their own.
- One "Importieren" for every file: the app finds out by the content what it is.
- No counters and no greetings that ask for attention.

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
- **Tools never move under the pen.** Where the toolbar lies and how big it is depends on the window
  only, never on the tool in use.
- A popover shows only what the strip beside it does not. A tap that closes a popover, a selection or
  a text box does nothing else; the pen writes at once.
- Everything that lies over the page keeps its distance by one shared value (`topReserved`).
- The page panel opens as a strip and grows to a grid on demand.
- Black paper on the dark backdrop has a hairline edge (`CanvasColors.pageEdge`); there a shadow
  shows nothing.

## Review checklist (run it on your screenshots before calling a screen done)

- Put your screenshot next to the specimen. Same calm? Same weights? Same amount of colour
  (almost none)?
- Exactly one filled/ink element that marks the main action or active state?
- Any coloured container, tinted icon circle, divider, outline or bold text? Remove it.
- Paddings on the 4dp grid and aligned across cards? Anything cramped or orphaned?
- Light **and** dark intentional? User colours still subtle?
- Works at 640dp and 412dp width and with long German words?
