# BetterNotes – Design language

Calm, minimal, content first – built from real Material 3 Expressive components, the way
Google's newest first-party apps are. The paper is the hero; everything else floats, is rounded
and gets out of the way. One accent colour, lots of quiet surface, motion with spring physics.

## Principles

1. **Quiet by default.** Neutral surfaces, one primary action per screen, no decoration without
   a job. If an element can be removed without losing meaning, remove it.
2. **Content is the interface.** Pages, thumbnails and handwriting carry the screen. Chrome is
   small, floating and translucent to attention (it fades while the pen is down).
3. **Soft geometry.** Large radii, pills and circles. No hairline dividers, no outlined cards;
   separate with space and tone.
4. **Expressive where it helps.** Shape morphing on press, springy toolbars, emphasized type for
   the one thing that matters on a screen. Never bouncy for its own sake.
5. **Tablet first, adaptive always.** Designed for 11–13" landscape, correct in portrait, split
   screen (half and one-third width) and on a phone.

## Colour

- Theme: `BetterNotesTheme` (dynamic wallpaper colour on Android 12+, otherwise a brand scheme
  with warm-gray surfaces and a clay accent). Only use `MaterialTheme.colorScheme` roles and
  `BnTheme`/`BnPalette`; never hard-code UI colours (ink/paper colours are data, not UI).
- **Backdrop** `BnTheme.backdrop` (= `surfaceContainer`) fills the window. **Panes** (`BnPane`,
  radius 28dp, `BnTheme.pane`) sit on it and carry content. Cards inside a pane use
  `surfaceContainerLow`/`surfaceContainer`, radius 20dp, no border, no shadow.
- Floating chrome (toolbars, pills, popovers) uses `surfaceContainerHigh`/`surfaceBright`
  with a soft shadow (≈ level 2–3) so it reads above paper of any colour, in light and dark.
- Colour is scarce: `primary` for the single key action (FAB, main button) and active tool,
  `secondaryContainer` for selected states, `tertiary` for tiny accents (badges, due counts),
  `error` only for destructive confirmation. User-chosen colours (folders, tags, covers) come
  from `BnPalette.tone(index)` (accent / container / onContainer).

## Typography

- UI: Google Sans Flex through `MaterialTheme.typography` (baseline + `…Emphasized` styles).
  Screen titles `headlineSmallEmphasized`/`headlineMediumEmphasized`, card titles `titleMedium`,
  supporting text `bodyMedium` in `onSurfaceVariant`, buttons `labelLarge`.
- Editorial serif (Newsreader) via `BnTheme.type`: `heroSerif` for the greeting on Start and big
  empty states, `headlineSerif` for dialog/empty-state headlines, `titleSerif` for document
  titles on covers. Use it sparingly – at most one serif line per view.
- Numbers that matter (counts, page numbers, timers, study stats): `BnTheme.type.numeral`
  (rounded cut) – tabular feel, friendly.
- Sentence case everywhere. German copy addresses the user with "du", short and concrete.

## Components (use the real Material 3 Expressive ones)

Material 3 **1.5.0** ships them – check the exact signatures in the library sources:
`HorizontalFloatingToolbar` / `VerticalFloatingToolbar`, `ButtonGroup` with `ToggleButton`s
(connected, morphing), `SplitButtonLayout`, `FloatingActionButtonMenu`, `WideNavigationRail`
(+ modal variant) and `ShortNavigationBar`, `LoadingIndicator` / `ContainedLoadingIndicator`,
`LinearWavyProgressIndicator` / `CircularWavyProgressIndicator`, `MaterialShapes` + `Morph`,
`IconButton`/`FilledIconButton`/`FilledTonalIconButton` with `shapes = IconButtonDefaults.shapes()`
and the size defaults, `Button(shapes = ButtonDefaults.shapes())`, flexible top app bars,
`SearchBar`/`AppBarWithSearch`, `ModalBottomSheet`, `TooltipBox`, segmented `ListItem` styles,
carousels, `VerticalDragHandle`.

Rules:
- Icon-only buttons always have a `TooltipBox` (plain tooltip) and a content description.
- Touch targets ≥ 48dp; pills 40–56dp high; toolbar icons 24dp, dense pills 20dp.
- Prefer bottom sheets and anchored popovers over full dialogs; dialogs only for confirmation
  and short text input. Sheets and menus get the expressive large radius (28dp+).
- Lists: no dividers; group with tonal containers (segmented style: 4dp gaps, outer radius 20dp).
- Empty states: `EmptyState` (icon, serif headline, one sentence, one action).
- Loading: skeleton-free; show `LoadingIndicator` only after ~300ms, progress of long tasks with
  a wavy indicator and a plain-language label.
- Icons: Material Symbols Rounded through `BnIcon(R.drawable.ms_…)`; outline by default, the
  `_fill` variant for the selected/active state.

## Motion

- Use `MaterialTheme.motionScheme` everywhere: `…SpatialSpec()` (springs with a little overshoot)
  for position/size/shape, `…EffectsSpec()` for alpha and colour. No linear tweens, no fixed
  300ms fades.
- Pressed states morph shape (round ↔ squircle) – it comes for free with the `shapes` parameters.
- Things that appear grow from where they were triggered (popover from its button, selection
  bar from the selection); things that move stay continuous (`animateItem`, `animateContentSize`,
  shared bounds for document card → editor where feasible).
- Draggable chrome follows the finger 1:1 and settles with a spring; snap targets give a light
  haptic tick (`LocalHapticFeedback`).
- While a stroke is in progress nothing moves or fades in the user's line of sight.

## Layout

- Edge to edge; respect `WindowInsets.safeDrawing` (status bar, cutout, gesture areas, IME).
- Window width classes: compact < 600dp → bottom navigation bar, single pane, full-width sheets;
  medium 600–839dp → collapsed rail; expanded ≥ 840dp → rail (expandable) + pane(s).
- Gutter between window edge and panes 16dp (8dp compact); content padding inside panes 24dp
  (16dp compact); grid gaps 12–16dp. Grids are adaptive (`GridCells.Adaptive`), never fixed counts.
- Max readable width for text-only content 720dp, centred.

## Editor specifics

- The page floats on the backdrop with a subtle shadow; nothing overlaps it permanently except
  small floating pills at the edges.
- One **floating toolbar** (pill) holds the tools; it is draggable and docks to bottom, top,
  left or right (vertical on the sides), remembers its place and can collapse to a single
  button. Tapping the active tool opens its options in a popover that grows out of the toolbar.
- Top-left pill: back + title + tabs. Top-right pill: undo/redo and the overflow. Bottom corner:
  page indicator / zoom. Each is its own small floating surface – no full-width app bar.
- Selection shows a contextual pill right above/below the selection bounds.
- Focus: when the pen touches down, secondary chrome dims; it returns on pen-up without jumping.

## Review checklist (do this on your screenshots before you call a screen done)

- Is there exactly one obvious primary action? Is anything decorative but useless?
- Do paddings follow the 4/8dp grid and line up across cards? Any cramped or orphaned element?
- Is text hierarchy clear with at most three text styles per card?
- Light **and** dark both intentional? Contrast OK on user colours?
- Does it still work at 640dp and 412dp width, and with German strings (longer words)?
- Would this look at home next to Google's own Material 3 Expressive apps?
