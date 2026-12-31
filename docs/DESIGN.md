# BetterNotes – Design language: "Ink & paper"

Black ink on warm paper. The interface is nearly monochrome, built from real Material 3
Expressive components, and gets out of the way of the page. Colour is an event, not a texture.

**The reference is `DesignSpecimenTest`** (`app/src/test/.../DesignSpecimenTest.kt`): run
`scripts/gw :app:testDebugUnitTest --tests '*DesignSpecimenTest*'` and open
`app/build/outputs/roborazzi/design_specimen_{light,dark,accent}.png` (snapshots are checked in
under `docs/design/`). Every screen must look like it belongs next to that image. If your screenshot looks more colourful, heavier or busier than
the specimen, it is wrong.

## The idea everything follows from

> **"Wer sucht, soll das auch finden. Wer es nicht braucht, wird nie damit konfrontiert."**
> Whoever searches shall find it. Whoever does not need it is never confronted with it.

BetterNotes can do a lot, and hardly anybody needs all of it. The way everybody takes every day (open a
notebook, write, find it again) is as simple as it can be. Everything special is there in full, one
obvious step beside that way. This is the core of the app: a new feature is only finished when it has
found its place by this rule, and the rule decides before anything below does.

**Where something belongs.** Ask how many people need it, and how often:

| It is ... | It stands ... | Example |
| --- | --- | --- |
| needed by nearly everybody, nearly every time | in sight, as few of them as possible | name, colour and four papers of a new notebook |
| a choice that has a good standard | behind "... anpassen", the standard is simply used | margin, distance of the lines, format, the other papers |
| something one settles once | in the settings, as the user's own standard | "my paper has squares of 7.5 mm" |
| only possible at times | not there at all until it is possible | what only a graph can do, while words are selected |

**How it is built.**

- *"... anpassen" is always in the same place:* the last tile of a row, the last row of a menu or of the
  window of a tool. It says in small what applies now. Whoever has found it once finds it everywhere.
- *One step, not two.* What is adjusted lies on one page, in the order in which it is wanted. There is one
  control for one quality, and it applies at once.
- *What is not as usual is seen in front* (a line, a chip), so that nobody wonders later why something
  looks or behaves differently.
- *Standards belong to the user.* They are never a fixed value in the code: everything that makes something
  new asks for them, and whoever needs lines of 15 mm every day sets them once and never again.
- *What is used many times in a lesson never moves a tap farther away.* Simple means fewer decisions, not
  more taps.
- *Moving things away is half the work.* The screen that stays is balanced anew: it must look as if it had
  never been any other way, neither emptied nor full.
- *Offered, never forced.* Nothing asks, blinks or explains itself while somebody writes.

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
| `BnTheme.keyboard` | the ground of a keyboard the app draws itself |
| `BnTheme.keyDigit` / `key` / `keyOff` | its keys: digits, everything else, what can do nothing now. Digits stand out most |

- **`primary` (the ink colour) is reserved** for: the single main action of a screen (filled
  `Button`, FAB), the active tool / selected chip / selected toggle, switches and sliders.
  Nothing else. A choice between equal options (theme, pen feel, template) is neutral like every
  other selection (`BnTheme.chosen`; `BnChip(neutral = true)`).
- **Never** use `primaryContainer`, `secondaryContainer` or `tertiaryContainer` as the background
  of rows, cards, sheets or large areas. Selection is neutral (`cardSelected` + filled icon +
  emphasized label). No tinted icon circles, no pastel fills.
- Secondary actions are `FilledTonalButton`/tonal icon buttons (neutral), tertiary actions text
  buttons. At most one filled button per view.
- `tertiary` is the only "colourful" role: tiny accents such as a recording dot, a badge, an
  unsaved marker. `error` only for destructive confirmation.
- User-chosen colours (folders, tags, covers) come from `BnPalette.tone(index)`; show them as
  small marks (a 10dp dot, a 4dp spine, the folder icon tint) – not as big coloured cards.
- Ink and paper colours inside notebooks are data, not UI. Colour swatches always carry a 1dp
  ring (`outlineVariant`) so dark inks read on dark chrome and light inks on light chrome.
- Never hard-code a UI colour. Check light **and** dark.

## Typography

- UI: Google Sans Flex via `MaterialTheme.typography`. Emphasis is **semibold (600), never
  bold**. Screen titles `headlineSmallEmphasized`; section titles `titleMediumEmphasized`
  (`BnSectionHeader`); card titles `titleSmallEmphasized`; supporting text `bodySmall`/`bodyMedium`
  in `onSurfaceVariant`; buttons/chips/nav `labelLarge`.
- The serif (Newsreader, `BnTheme.type`) appears **at most once per view**: `heroSerif` for the
  greeting and big empty states, `headlineSerif` for sheet/dialog headlines, `titleSerif` for the
  wordmark and the titles of notebooks on covers. In one row with icons it is moved down a little
  (`serifCentred`): the middle of its capitals is the middle of the icons.
- Larger letters and longer languages keep whole words: a popover grows with the letters, by a third at
  most (`withLetters`), and the label of a tile takes a second line (`TileRow`). A short text that needs
  two lines breaks into two of about one length (`LineBreak.Heading`; `headlineSerif` brings it). A
  greeting does not: it breaks before the name.
- **A time never pushes anything around.** A clock that runs has the room of the widest time it can show
  (`TimeSlot`), and no time is ever cut.
- Mathematics is set in the same serif wherever it stands: line, key, chip, pill (`SetFormula`). Letters
  are italic, digits, brackets and names of functions upright. That does not count as the one serif line
  of a view. Words around it stay Google Sans Flex.
- From five digits on a number stands in groups of three (`SetFormula`). The space is drawn, never typed.
- Numbers that matter (page counter, timers, zoom): `BnTheme.type.numeral`.
- At most three text styles per card. Sentence case. German addresses the user with "du".
- **One word for one thing.** A notebook is "Heft" in German and "notebook" in English wherever the app
  speaks of one: on buttons, in questions and messages, and for what a folder holds ("3 Hefte"). There is
  no "Dokument" and no "Notizheft" beside it. "Whiteboard" stands where only a whiteboard is meant, "PDF"
  for a file that comes in or goes out. What other apps and Android call their things stays as they say
  it, and so do names that are stored or read elsewhere (`documents`, `notebook.json`,
  `Documents/BetterNotes`).
- What says that something is wrong is read to its end: in two lines where one has no room, then smaller,
  and a chip that is of no help beside it gives way. It never fades.
- What goes on beyond an edge fades there over 16dp. Lines in a list with few places roll by whole lines,
  and a bar 3dp wide beside them says where one is.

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
- Touch targets ≥ 44dp (48dp on phones); pills 44–56dp high. Only the caps of the formula keyboard may be 46dp apart in a low
  and narrow window, where the page needs the room (see "Editor specifics").
- Prefer bottom sheets and anchored popovers over dialogs; dialogs only for confirmation and
  short text input. Sheets, menus and popovers: radius 28dp, `BnTheme.floating`/`pane` fill.
- Lists never have dividers; group with `BnListGroup`.
- Menus are `LibraryPopover` / `PopoverMenu` with `BnListGroup`s. What is needed in a lesson stands
  on the first level; rare things sit behind one row. Deleting comes last and in `error`; what
  cannot be taken back asks first. What can never work on this device is left out, not greyed out.
- **"... anpassen".** In front stands what one does, behind it what one sets. The last row of a menu or of
  the window of a tool leads there (`AdjustRow`): its icon, its name, in small what applies now, a
  chevron. It opens a page in the same window (`AdjustSteps`, `AdjustPage`) with the way back and the
  same name on top. What is set applies at once, without a "Fertig". Back goes one step, a tap beside
  the window closes it, and opened again it begins in front. There is no third level and no window over
  a window. What is not as usual is seen in front. The second of two quick taps means nothing: what has
  come lies where something else was tapped.
- Sheets start with `SheetHeader` or `LibrarySheet`; their content begins under the title, at 24dp. Title
  and content stand at the same height in both.
  A level inside a sheet has its back arrow in the header (`onBack`) and a `BackHandler`, and no
  "Fertig": it is a page of the same sheet (`StepContent`), never a second sheet on top. Back from it
  the page before stands where it was scrolled to. Only "Papier anpassen" of a new notebook has one, which
  leads back: these settings end with a button at that place everywhere else, and one looks for it. The arrow is level with the capitals of the first
  line of the title. Title and actions fit at 360dp in German, else the actions are icon buttons.
- However much is in it, a sheet ends 8dp below the status bar; what goes on further down fades out
  over 24dp (`sheetScroll`), and nothing fades where nothing follows.
- The button that ends or confirms something never lies in a row that scrolls. A text button under a
  text stands with its icon or words on the edge of that text, not with the room around them (`ActionBelow`).
- `widthIn(max = …)` has no effect after `fillMax…`: `wrapContentWidth`, then `widthIn`, then
  `fillMaxWidth`.
- The same task has the same component everywhere, and nothing looks like a button or a switch that
  is none.
- Cards: `BnTheme.card`, radius 20dp, 10–12dp inner padding, no border, no shadow. Thumbnails
  inside: radius 12dp (10dp on the cards of the page overview, see there), the page's own paper colour,
  1dp soft shadow.
- Floating chrome: `BnFloatingSurface` only (white/charcoal, hairline edge, soft wide shadow). The
  menus of the library have the same hairline. The shadow is our own (`floatingShadow`): the same on
  every side and wherever in the window a bar lies, light enough for white paper in the dark theme. It
  is seen for 40dp (`FloatingShadowReach`); by so much the layer of a surface that fades is larger than
  the surface (`floatingLayer`), else the shadow would end in an edge.
- What cannot be used at the moment but keeps its place is seen with 38% (`DisabledAlpha`).
- Buttons are 40dp high in every sheet, and a text button has a shape of its own when it is pressed
  (`ButtonDefaults.shapes()`), like all the others.
- A short message (`BnSnackbarHost`) looks the same wherever it appears. In the dark it is a floating
  surface like the bars of the editor: same colour, hairline and shadow, the words in `onSurface`, its
  action in `primary`, both with a contrast of at least 4.5 : 1. In the light it is dark. A message is
  read in passing and never the brightest thing on the screen.
- Empty states: `EmptyState` (icon, serif headline, one sentence, one action), in a pane as
  `PaneEmptyState`: always in the middle, a little above the centre, whatever stands over it.
- In a group where one row has an icon the others keep its place free (`keepsIconPlace`), so that all
  words begin at one edge. What is chosen from a list has its tick at the end.
- A row with a switch is the switch as a whole: one thing to touch, with one name and one state.
- Colours to choose from are `ColorSwatch`es, in the library (`Swatch`, 24dp in 44dp), for pens (28dp)
  and for paper (30dp, `ToneSwatch`, with a line of `onSurface` 26 % instead of `outlineVariant`): the
  chosen one with a ring of 2dp in `outline`. The first dot, not the room around it, stands under its
  label (`swatchInset`). Paper has names a screen reader can say, ink has its number.
- A choice of colours that fills a sheet goes from edge to edge (`DotRow`): one row, two only where a finger
  could not tell the dots apart. Here the ring stays inside of both margins, and the touch area
  reaches half way to the neighbour.
- Choices in a sheet have one height, 40dp, whether joined (`ChoiceRow`), single (`BnChip` for the formats) or
  round (the colour of one's own), and 8dp between them in both directions.
- **Paper is shown, not named by a symbol** (`PaperPicture`): the painter of the pages draws it, with
  the distance, tone and margin this user has. What is too fine to be seen in small is looked at from
  closer by; tiles beside each other have one scale, so that wide lines look wider than small squares.
  At least four lines are seen all the same (`lineScale`), else lined looks like blank. The paper on the
  last tile has a scale of its own: choosing it changes nothing about the others.
  A small tile is full of its pattern; what a margin does is seen on the sheet. The lines are 1.6
  times as strong as on a page (1.25 times on the large sheet). Dots are copies of one that is drawn once,
  whole pixels apart and 1.2dp across, or a third of the way to the next (`PaperDots`): a renderer that places each for itself makes
  one heavier than the next.
- **The last place of a row leads on**: "Anpassen" after the papers, "Eigener" or "Eigene" after the distances, the
  palette after light and dark, "Eigenes" after the formats, "PDF als Papier" under the patterns. What lies
  behind it is only there once it is chosen.
- `PaperSettings` are the same everywhere. Under 480dp the sheet with its words stands above them and
  stays while they scroll; from there on it stands beside them. It is only so large that one sees the
  colour follow below the distance. A quality that a paper does not have is
  not there, never greyed out.
- **A number that is typed counts at once**, so that the picture follows. One that is not possible is said
  beside the label, or under it where there is no room, and the value from before the typing is back:
  the 6 on the way to 60 was never meant.
- **Sharing is one sheet** (`ExportSheet`), wherever it is asked for. From the library, where no page is
  open, it says the name of the notebook instead of asking for pages. The work says how far it is and can
  be stopped; what goes wrong is said there, with its reason.
- A short list closes its gap when a row goes (`ShortListGroup`); a lazy one uses `moving()`.
- A number and its unit stay on one line, with a no-break space between them (`dataSize`).
- A question names the thing it is about ("„Biologie LK“ endgültig löschen?"), says only what applies
  to it, and its button says what happens. "Abbrechen" and "Zurück" never change anything.
- Loading: nothing for the first 300ms, then `LoadingIndicator`; long tasks get a wavy progress
  indicator with a plain-language label.

## Motion

Motion explains, it never decorates: it says where something came from, where it went and what the finger just did. When nothing changes, nothing moves and no frame is drawn.

**Laws**

1. **Answer first.** The first frame after a touch shows the answer. What was decided (page moved, notebook dropped, sheet confirmed) is done at once; the movement only shows it. Work never waits for an animation.
2. **Nobody waits.** Input is taken during every movement. A second touch catches what moves and sends it on from where it is, with the speed it has. What is leaving takes no touches: they go to what lies under it.
3. **The finger owns what it holds:** 1:1, from the point where it was gripped (no jump at the touch slop). What it lets go keeps its speed.
4. **The pen owns the page.** From the moment it touches, the page stands still to the pixel. While a stroke runs nothing moves near it and no loop asks for frames.
5. **One reason, one movement; the same kind of change moves the same way everywhere** (table below). No stagger, no second bounce, no movement that starts by itself. The only things that run on their own are a loading indicator and the recording dot. (The welcome is a stage of its own, see there.)
6. **Never two contents on top of each other.** The old one goes, then the new one comes.
7. **Cheap.** Animated values are read only while laying out or drawing (`graphicsLayer {}`, `offset {}`, `drawBehind {}`, `Modifier.layout {}`). A movement composes its content once, not once per frame. Content whose room changes size is measured once at its final size and uncovered.
8. **"Remove animations": everything arrives at once and nothing is lost.** Compose does this by itself; loops of our own (the canvas) ask `ValueAnimator.areAnimatorsEnabled()` when a movement begins.

**Specs.** Always `MaterialTheme.motionScheme`; no numbers of one's own, no tweens.

| Spec | For |
|---|---|
| `fastSpatialSpec` | small things and parts of a surface: popover, tick, pin, chevron, a page card settling, resizing |
| `defaultSpatialSpec` | large things: page, card, panel, column, toolbar, the tool disc, the level of a pane |
| `fastEffectsSpec` | colour and alpha of what goes, of small things and of selected states |
| `defaultEffectsSpec` | alpha of what comes; chrome stepping back |
| `slowEffectsSpec` | a size that must not swing: a popover that gets another content, a card that becomes a page, a name that opens beside a number |
| Canvas | `SpringAxis(420, 0.92)` for every move of the page, friction 4.2/s for a fling, `SpringAxis(700, 0.72)` for the pull disc |

Three exceptions:

- During the back gesture the finger is the clock. Only there `tween(300, CubicBezierEasing(0.3f, 0f, 0.6f, 1f))`, because a sought spring would already be home at half the way.
- A keyboard the app draws itself comes and goes like the one of the system, and that one has no spring. It takes the time and the curve the system's keyboard was last seen with on this device (`KeyboardCurve`), and until then `tween(285, CubicBezierEasing(0.2f, 0f, 0f, 1f))`. What moves inside it, and the page that makes room, keep their springs.
- What goes over into the ink of a page is counted by the canvas in the time of its frames, not by a spring that would swing beyond the line: the glide of a shape 170 ms, a scribble that goes 160 ms, a line that closes round a selection 180 ms. All three end at once when the pen comes back.

**Which change uses which**

| Change | Movement |
|---|---|
| Notebook opens / closes | `PageFlight`: the page grows out of its card and goes back into it; the library stands still underneath. No card in sight: fade and 0.96 |
| Another tab | the new one fades in over the old one, which stays opaque; no scaling |
| A level deeper and back (folder, second level of a popover, pill or sheet) | `StepContent` with `depth`: the old is gone after a third, the new comes 24dp from the end; back is the mirror image |
| Other content in the same place (section, grid/list, selection header, options of another tool) | `StepContent` without depth: the same fade, no shift |
| A keyboard of the app | rises from the edge it belongs to and goes there again, measured once and only moved. Its keys can be pressed from the first frame |
| A line comes into it | sign, formula and field glide to their new place together; what goes is gone in the first third, the new line comes in the second half. No key moves |
| Its row between lines and keys says something else | the fade of `StepContent` without depth. A key brings it, so only what comes is composed, once (`InTurn`) |
| Popover | grows out of its button from 0.82, goes back into it; a new one may open while the old one still goes |
| Sheet | rises, and always leaves downwards, also after a choice: `SheetHost` + `rememberLeavingSheetState` |
| Change in a list (sort, pin, move, delete, add) | `moving()`; what was acted on flies above the others |
| Floating chrome comes / goes | fade and 0.94 from the edge it belongs to, together with its shadow |
| Selected tool | the one ink disc travels. Every other selected state fades in its place |
| Tick, pin | springs into its place |
| Dragged thing | lifts out of its own place, hangs on the finger, flies on into the target with the finger's speed; nothing takes it: home again |
| A second notebook comes / goes | comes in at its edge while the other one makes room, goes out there; it slides, it does not grow |
| Two notebooks change places | the sheets pass each other, the active one above, over the plain desk; the page numbers go at once and come when the sheets lie |
| A tab is lifted | it comes loose where it is, and the way of the finger draws a card out of the bar. Over a half the page makes room at once, as soon as the finger lingers |
| It is let go | over a half the card grows into the place of the page, with the speed of the finger; a page that lies there already takes it in. Anywhere else it goes home and is a tab again |
| A selection is pulled | it hangs on the finger where it was gripped. The page it would come to has a fine line around it, which fades from one page to the next; near an edge the pages begin to move, faster the nearer it is. Over the other half it takes the size it will have there, and over paper of another tone the colour of its ink: one look fades into the other |
| The selection is let go | on another page it glides inside if it reaches over the edge, on its own it lies where the finger left it as long as its middle is on the page. It stays selected. Where it cannot stay it flies home |
| A handle of a figure is pulled | its dot grows as the handles beside the set square do, the figure follows in every frame with its measures on it. A number that has to give way glides to its new place (never swings), one that loses its room fades. Taken back, the handle springs home |
| A figure catches | nothing jumps and nothing flashes: a soft tick, and a ring or a hairline in the accent colour that is there with the catch and fades in 140 ms when the hand leaves |
| A half asks for a notebook | the question comes in like a notebook; what is chosen fades in over it |
| The name beside a page number | opens for two seconds and closes; the number does not move |
| The knob of a slider on the page | grows and rises under the finger before it is known what the finger wants, hangs on it, and is small again 0.9 s after it. The curve is the real one in every frame and is never bent on the way |
| The curve of an open graph | bends from one term into the next and never passes its goal; where one of them has gaps the old curve fades out before the new one comes. A number that is pulled fast is followed at once |
| The point on a curve | grows under the finger and runs along the curve. At a zero, a peak or a crossing it holds, and the finger goes on underneath. Small points show where that will be |
| A stroke becomes a shape | the line glides from where the hand drew it into its place, corners into corners. A pen that moves on is followed at once, a pen that lifts has the shape |
| Ink is scribbled out | the word and the scribble fade together, as one picture; nothing around them flickers |
| A line selects what it encircles | the ink pales while a dashed line draws in from it, whose gaps close as it becomes the frame of the selection |
| A finished graph is tapped | the handles are there in the same frame, the keyboard comes when it was no double tap. The ink itself does not flicker |
| The divider | both pages follow the finger, as in a pinch; let go it springs to a third, half or two thirds. A half that would close fades before one lets go |
| Docked chrome moves to another edge | hangs on the finger; the page glides once, after release |
| Page on the canvas | each axis by itself; every move ends at a place the page may rest at; far jumps show only the last screen |
| Something found, undone or redone out of sight | comes into view first, then lights up once |

Pressed states morph their shape (comes with the `shapes` parameters of the Material components).

**Haptics.** One event, one haptic. *Tick*: a detent is passed, a choice changes. *Threshold*: letting go would now do something. *Toggle*: on / off. *Confirm*: it is done (page added, notebook in its folder). *Long press*: once, when the hold is recognised. On the canvas (`Tick`; the chrome has `ChromeHaptics`) two more: *Soft*: something is noticed, the pen meets an edge. *Reject*: it does not go on here. The pen is felt once when its stroke becomes a shape, once when what it scribbled through goes, and stronger (*long press*) when it holds what it has encircled. The knob of a slider is felt where it stands on a whole number or at its end and where its line goes no further; single steps are not. The corner of a shape is felt (*soft*) when it catches: an angle, equal sides, a printed line; not when it lets go. A selection that comes to another page is felt once, and so is one that cannot stay there.

**Delight has five places and no more:** a notebook opens, a page is added by pulling, a pin goes in, a folder takes a notebook, a tool is picked up.

**Proof.** A movement is done when there is a film strip with the clock held (16ms steps; also one that is interrupted half-way), a test that touches during the movement, and a count: `changeCount` of `Recomposer.runningRecomposers` must not grow with the number of frames.

## Layout

- Edge to edge; respect `WindowInsets.safeDrawing` (bars, cutout, gestures, IME).
- Width classes: compact < 600dp → bottom bar, single pane; medium 600–839dp → collapsed rail;
  expanded ≥ 840dp → navigation column directly on the backdrop + pane (as in the specimen).
- Window gutter 16dp (8dp compact); pane content padding 32dp horizontal / 28dp top (16dp
  compact); gaps between cards 12dp, between sections 20–24dp. Everything on a 4dp grid.
- Grids are adaptive (`GridCells.Adaptive`), never fixed counts. Text-only content ≤ 720dp wide.
- Under a header 8dp stay free: what is scrolled away ends there, not at the buttons.
- What scrolls sideways (a path, tabs) fades out where it goes on (`fadingEdges`).
- Whitespace is a feature: when in doubt, remove an element rather than shrink the gaps.

## Library

- The header has the title at the start and round `HeaderButton`s: navigation (medium and compact),
  search, options (⋮). Sorting, filters and the view live in the options menu, not in the header and
  not over the list: folders and notebooks begin right under the title.
  Search and options stay in their place while the list is scrolled, in Start as in the notes. The
  greeting is the first line of the list of Start: it goes with it, and nothing takes its place.
- The options of a list are one `OptionsMenu`, the same in the notes and on Start: what one does in
  front, and the pages "Filtern", "Sortieren" and "Ordner" behind it. A choice closes the menu; a filter
  that is chosen has the tick, and chosen again it goes.
- Never a silent filter. What a list is narrowed to stands above it, a chip for each part
  (`FilterChips`), wherever it was set, and one tap takes one away. The chips scroll with the list; when
  a filter is new, or one comes back to it from another section, the list begins at its chips. A filter
  ends with the folder it was set in, with its tag and with "Notizen" in the left column, which is
  everything; it outlives a look at Start, an open notebook and the app being put away.
- Folders lie among the notebooks: the same cell, the same place for name and line below, a folder
  made of paper instead of a cover, with the first notebooks looking out. Folders come first.
- A long press lifts a notebook or a folder; it can be dropped on a folder, on a step of the path or
  on "Notizen" to go one level up. The target grows, whatever cannot take it stays still.
- While notebooks are chosen the folders step back: a tap on one neither opens it nor ends the choice,
  but what is held over it goes in. The mark of a chosen notebook is in the ink of its paper
  (`PageMark`): seen on white as on black.
- Folders and tags stand in the order of the user's language everywhere, 2 before 10
  (`rememberNameOrder`).
- Pinned notebooks come first where they are anyway ("Weiterarbeiten", their folder) and carry the
  pin. There is no section of their own.
- One "Importieren" for every file: the app finds out by the content what it is.
- What another app shares asks one thing, "Wohin?", over that app. The most likely place is the first
  row and says where exactly ("Nach Seite 12"); the others are a new notebook and the picker. No
  preview and no options: a photo is turned and scaled without a question.
- No counters and no greetings that ask for attention.

## Settings

A menu of few points (`SettingsMenu`), and behind each a short page (`SettingsPages`): nobody scrolls past
what others need to find what he wants.

- *Each point says in small what applies now* ("Liniert mit Rand, 9 mm, A4", "Zuletzt gesichert heute,
  14:32"). Often that is the answer, and nobody has to go in.
- *Trouble comes to the front.* A backup that does not go on without the user is named in the menu, with the
  one red sign there is. What will be over at the next attempt by itself is said on the page only.
- From 840dp of pane on the menu stays at the left with the page beside it, elsewhere the page takes its place
  and an arrow leads back. Which page is open is in `LibraryNavigator.settingsPage`; beside the menu a page
  is no step of its own for "back".
- *A page is for choosing, a sheet for one task* that is done and closed again (an account, a language, bringing
  notebooks back). A row that leads to a page has a chevron, one that opens a sheet has none.
- A page has at most three groups. A heading only says what the page does not say already.
- *Shown rather than described:* light and dark are small pictures of the app in its own colours, pressure is a
  stroke that changes while one slides, paper is the sheet itself.
- A new setting goes to the page where one would look for it. It is a new point of the menu only if it fits
  none of them, and the menu never gets longer than one screen of a phone.
- Texts elsewhere that say where something is name the point of the menu ("in den Einstellungen unter Papier").

## Editor specifics

- The page floats on the backdrop with a soft shadow; nothing overlaps it permanently except
  small floating pills at the edges (see the specimen's toolbar).
- One floating tool pill: tools as `BnIconButton`s, the active one filled with ink; a hairline
  separator, then colour swatches (selected swatch gets a ring) and width dots. Draggable,
  docks to bottom/top (horizontal) or the sides (vertical), collapsible.
- Top-left pill: back + title + tabs. Top-right pill: undo/redo + overflow. Bottom corner pill:
  page indicator / zoom. Separate small `BnFloatingSurface`s – never a full-width app bar.
- **The menu of a notebook (⋮)** has up to six tiles for what one does in a lesson, in rows of two or three:
  none stands alone, whatever the window has room for in its bars. A tile that is on (bookmark, two notebooks,
  read mode) has the darker tone. Under them one row, "Seiten anpassen" ("Whiteboard anpassen"), says paper and
  direction as they are and leads to them, to the view, to drawing with a finger and to what is there only now and
  then. The word for fitting says what happens: "Ganze Breite" where pages lie below each other, "Ganze Seite"
  where they lie beside each other, "Alles" on a whiteboard.
- **The window of the pen** has the kinds of pen, the sample line and the width; what one sets once lies behind
  "Stift anpassen". **The window of the shapes** has two tiles, set square and coordinate system, and the colours and
  widths of the pen in one row, because shapes draw with the pen. That row (`QuickInk`) is the one of the strip,
  and the pen has it in its window where the strip is missing: its first and last dot are 20dp from the edge.
- **"Schwarz und Weiß immer lesbar"** has this one name for the pen, a text and in the settings, in short "Immer
  lesbar". It is a rule about black and white, so it can be set with a coloured pen in the hand. Switched off for everything,
  the pen and a selection do not offer it.
- Selection shows a contextual pill right above/below the selection bounds. A bar that does not fit
  fades out where it goes on, on both sides.
- **The windows of the tools** are one family with the menus: what has a field of its own (tiles, rows, the choice, the
  sample) is 8dp from the edge and from the next, so its corners of 20dp run along with those of 28dp; what has none
  (slider, label, dots, hint) is 20dp from the edge. One row alone is a pill of 56dp like the bars beside it.
- **The bar of a selection** is one level deep: behind the colour stand the five colours and, for ink, a step thinner
  and a step thicker. Steps and not widths, because what is selected may have many; each is seen at once on the page,
  and where ink cannot go on that is felt and nothing else happens. "More" has the graph first, then what one makes of
  the selection, then its place among the others, and "Immer lesbar" only where black or white is selected.
- **The open tab is always in sight**, whatever makes the strip narrower, and a tab that is in sight does
  not move when it is tapped. The tabs a strip begins with are there with the cross of the open one, and nothing
  of them grows. In a narrow window the only name has all the room there is, and
  where it could not be read beside its cross, the notebook is closed by the menu.
- When the pen touches down, secondary chrome dims; it returns on pen-up without jumping.
- **Tools never move under the pen.** Where the toolbar lies and how big it is depends on the window
  only, never on the tool in use: the tool that is tapped stays under the finger, and the settings of
  another one take the place of the old ones.
- A popover shows only what the strip beside it does not. A tap that closes a popover, a selection or
  a text box does nothing else; the pen writes at once.
- **What comes finds its own place; the toolbar and the page do not move for it, not by a pixel.** The
  bar of a recording lies 8dp under a toolbar at the top, in its middle, and under the first row when the
  toolbar is elsewhere or gives way to the formula keyboard (`RecordingPlace`). It leaves the toolbar its whole room: folded, or with a tool
  that has no settings, the bar stays where it is. Only in a narrow window, where a toolbar at the side
  reaches up to it, it steps aside. The search, running work, the page number and the pill at a
  selection make room for the bar. In a window lower than 480dp the player has one row from 460dp on, elsewhere from 560dp:
  a phone that lies has no height for a second one.
- Beside a toolbar at the side a popover is as wide as the room that is left: it never lies on the tools.
- What stands at the lower edge (page number, notices) stays 8dp from the edges of a narrow window
  and makes room for the hits of a search above the keyboard. The page number leaves its corner to the
  line of making room while that lies there: its grip can be anywhere at the edge of the page.
- The page panel opens as a strip and grows to a grid on demand. The strip has the title above its
  tools; the grid has room for both in one row, so its pages begin a row higher. While it grows, the
  title and the switch stand still and the tools come out from behind the title. Where the window is too
  narrow for that, the grid has its tools below the title too, and nothing but the pages changes. The
  buttons of the panel stand on the line of the pill beside it and are as neutral when they are on.
- **The page panel is as it was left**, in the next notebook and also after the app was ended
  (`AppSettings.pagePanelOpen`, one value for all notebooks). It is there with the first frame of the
  notebook: nothing slides in and the page does not move. A window without room for it starts with the
  sheet closed and says nothing about the panel. Back closes it too, but may only be the first step out
  of the notebook, so that counts once one has stayed for two seconds. A folded toolbar unfolds.
- **The overview of the pages is one thing** in the strip, in the grid and in the sheet of a phone.
  While pages are chosen, the number stands where the title stood, the tools stay where they are (only
  the one that ends it can be used), and what can be done with the pages floats in one pill at the lower
  edge: all of it at once from an 11 inch tablet on, only what does not fit waits behind "more". Nothing
  in the pill changes its place; what these pages cannot do is grey. The end of the list, a page that is
  held and messages rise above it.
- A whiteboard is one page without an end: its panel shows it and offers nothing else, no choosing, no
  adding, no grid.
- **Only what is seen is chosen.** A page that goes away or out of sight leaves the selection, and with
  the last one the selection ends.
- **A page card has the same border of 10dp on all sides**, and the corners of the picture are those
  of the card minus the border. The place of the picture has the shape of the pages of this notebook
  (slides make low cards), a page of another shape lies in its middle. All cards are equally high, and
  number and bookmark share one line. In the panel the cards are wells, in light and in dark.
- The mark of a chosen page is drawn in the ink of its paper, dark on light paper and light on dark
  paper whatever the theme: a ring is empty, a full disc with a tick is chosen.
- The export sheet comes with what was marked, else with all pages. "Heute (3)" is one more choice,
  and only there when these are not all. The file makes its own name, one that would be written on a
  sheet: "Analysis II", and for the pages of today "Analysis II 23.12.". "Teilen" is the one filled
  button and leads to the share menu without a step in between.
- Black paper on the dark backdrop has a hairline edge (`CanvasColors.pageEdge`); there a shadow
  shows nothing.
- What lies on the paper (frame, handles, lasso, cursor, glass, dashed lines) follows the paper
  (`CanvasColors.inkOn`, `handleOn`), what floats above it (pill, keyboard, grip) follows the theme. On white paper in the dark theme the set square is printed in ink
  and the pill on it is dark.
- What marks a page as a whole (the line around the one a selection would come to) lies outside of the paper, in the
  ink of the ground: at the edge of white paper on the dark backdrop a line of either tone is not seen.
- **Ink is always on paper.** What is pulled looks as it will on the page it would come to: black writing turns light
  over a dark board, as it does when it lies there. Beside the pages, over the gap between two notebooks and where it reaches
  over a page of another tone it has a piece of that paper under it. So it is seen everywhere, and nothing changes when it is
  let go.
- **A figure is held at its handles.** One figure alone has a dot at each node of its line, a rectangle at its four
  corners (it stays one), an ellipse at the ends of its two axes (the middle stays), and the turning handle when it is closed;
  no frame. Freehand ink, and everything selected together, keep the frame. The line itself, and the inside of a closed
  figure, moves it; the empty room beside a slanted line belongs to the page. The middle of whatever is selected moves
  it, also when it is smaller than a fingertip. A tap with the finger on its line selects a figure, also with one
  that draws: the dot it began is no ink then.
- **A line may begin on a figure.** An altitude, a median and a radius all do, and a pupil aims before drawing. A pen that
  rests on a figure therefore only shows its handles, and draws on from there as if nothing had been; it takes hold of
  the figure after a second, with a tick, and pulls it then. Lifted, it leaves nothing selected and draws again. A short tap of
  the pen stays a dot: also that is geometry.
- **A figure in the hand is a drawing in a maths book.** What there is to measure stands on it: the length beside each side,
  the angle in its corner under a small arc, a right angle as the mark that is taught for it and without a number, `r` on the
  radius of a circle, both half axes of an ellipse. The numbers are written on the paper in the ink of its lines (13 dp, in the type of the app), quiet,
  and stronger where the hand changes them. They fit together: the angles of a triangle add up to 180°, sides that are the same say the
  same, and parallel ones of the same length share one number: a rectangle has two, at the upper and the right side as long as those are free. A length is said to the millimetre, one that stands still on half of one as it is ("1,25 cm"): what catches between the squares can
  be read. What has no room is left out, never made smaller, the angle in the hand last of all; nothing overlaps, nothing is below the hand, and a number keeps its
  place while that is any good. A line and a single arc have one measure, that is in the pill beside the hand ("6,3 cm · 37°").
  Let go, all of it can still be read for a moment, also what the hand had covered, and the bar of the selection and the turning handle come after it, not over it.
- **It catches without a word.** What holds a figure is shown by a thin ring at a point or a hairline along a line, in the
  accent colour, three at the most. There is no text for it and no colour of its own.
- A sheet or a dialog that shows a list or groups keeps its height while one types or changes the group
  (the choice of a notebook, the stickers): nothing jumps under the finger.
- A notebook opens where it was left, to the pixel, also when the page panel was opened or closed in
  another one meanwhile: what is kept is the middle of what is seen.
- One thing is measured at a time. What has one measure says it in the pill, a figure with several has them on itself, never
  both, and never below the hand.
- What comes onto the paper with a tap lies where nothing is: beside ink, images and whatever else lies
  there. A graph becomes smaller, or takes the page to a free place further down, before it covers
  writing. On a phone, where it is as wide as the window, it stands right below the task and begins
  where that begins: all of the task stays in view.
- **What is ink looks like ink.** The slider of a finished graph is a number line with a dot on it and its
  value above, on the glass as on paper: no handle and no hint that it can be pulled. Knob, value and
  the room between them become large only under a finger, on a ground of paper, and what they would touch gives way.
  The knob itself is always a whole circle, and there is only one of it: where it was before there is the line.
- **A curve answers.** A finger on the curve of an open graph has a point there, and the pill says which one it is: `T(1|−2)` with the
  letters a pupil writes, and ≈ where the numbers are rounded. A tap leaves a small cross, another tap takes it
  away. The words of the pill are those of the notebook, set in the mathematical face.
- A graph is finished when it is ink, and can be taken up again at any time by a tap on its curve. Nothing on the page says so.
- A finger that scrolls comes first. A knob takes it only when it goes clearly sideways, and rests before
  where the page itself moves sideways. The pen always writes, on a knob too.
- The page moves only for something that would not be seen otherwise, and goes back together with the keyboard it
  made way for, as far as what has just been made there stays in sight. It moves once and never under a hand, and whoever moves it himself has decided:
  then it stays.
- The formula keyboard stands at the side in a low window and leaves a third of it to the page. In a narrow one its caps
  become narrower for that, down to 40dp with 46dp from one to the next, and not smaller.
- What is written above a graph is read whole or not at all: no line half behind the pills or the bar of a recording, no word cut by one of them. The
  graph becomes a little smaller for it, never so small that it is hard to read. Where even that is not room enough, a line is cut
  rather than the graph. On a phone the graph stays in the middle: a page that slips to the side shows more of the table and no more
  of the task.
- What comes and goes together is one movement: page and formula keyboard set off in the same frame, a message
  above it goes with its edge, and what only gives way fades where it is and as it is.
- A button that cannot do its work yet is grey and says why when it is tapped, at the place where
  something is missing ("Fertig" on the formula keyboard).
- **The pen is enough.** It scribbles out, makes clean figures and selects what it encircles, and stays the pen
  all the while: no tool changes and no button lights up. A rest makes the figure, resting on takes what is in it, and the
  same hand can pull it away. One rule for every closed line: with the first rest it is a figure, and held on it
  takes what it goes around. A mark in the middle of a circle is nothing one goes around, and what touches a figure or has its
  middle belongs to it: such a figure stays. Undo gives the line back as the hand drew it, and only once more takes it away.
  Undone once, a shape is the line again as the hand drew it; undone twice, it is gone.
  A rest on the way costs nothing: the pen that draws on has its line back at once, and the shape comes with the next rest.
  Whoever wanted the line and not the selection presses undo: the line is there, and nothing older is gone.
- **In doubt ink stays.** A scribble that goes too little is drawn once more; a word that goes against the will is
  a fright. Hatching, underlining and shading stay, also in a printed field, and so does all of a graph or a slider.
- A gesture is explained once, when it has happened for the first time, with "Rückgängig" beside it and the place where it can
  be switched off. After that the fading says enough. That "Rückgängig" means the word that is gone, whatever has been
  selected since; when something else was done it goes, and the rest can still be read. What happens meanwhile is said
  at once, and this comes back after it.
- A highlighter along printed text lies on the line. Nothing else says so: no frame around the line,
  no buzz, no message. In doubt a stroke is what the hand drew.

## Two notebooks at once

Two sheets of paper on one desk, not two windows.

- Side by side on windows from 840dp width, one above the other where the window is higher than wide.
  Turning the tablet turns the arrangement and nothing else.
- **The sheets.** Their inner corners are round (20dp), their outer edges are those of the window. The desk
  shows between them, 12dp wide, in a tone of its own (`splitGapColor`). No line, no shadow. Wherever
  else it shows for a moment, it has the tone of the backdrop.
- **The handle** in the gap is a pill of 5 x 48dp; it grows under a finger. The grip around it is 32 x 72dp
  and shares its input with the pages below: only a pull along the axis moves the divider. On paper the pen
  always writes; in the gap there is none, and there it pulls the handle like a mouse.
- **The menu of the handle** has the three things one does to two sheets, as they lie: only the left one,
  the other way round, only the right one. What cannot be done is not there: a half that asks for a
  notebook is not shown alone. A tap opens the menu, a second one straight after makes both halves the
  same size and leaves no menu behind. Enter opens it, too. One above the other the menu opens below the
  handle, clear of the bar of the upper half, and the handle stands in the middle of the pages, not of the
  window with the panel.
- **The active half** is the one whose name is filled in the capsule of the tab strip; its page number is
  the stronger one of the two. Around the sheet itself there is nothing.
- **The chrome exists once** and acts on the active half. Only the page number is there twice, each at the
  outer corner of its half. What has just come into a half says its name beside the number for two
  seconds, no wider than the room beside the toolbar; where that is less than a short word, or the number
  stands at the top, it does not. The number of the other half shows the pages of that one; the panel is
  closed by the number whose pages it shows. With two notebooks the panel and the bar of a recording say
  whose they are.
- **In the tab strip the two are one capsule** in front of the other tabs, in the order in which they lie.
  Too long, both names give way evenly, never below 64dp; a short one leaves the other what it does not
  need. A tap on a name goes to its half; on the one that is active it says once more where it lies.
  Holding it opens the menu of the half, where it is also renamed.
- **A tab is a thing.** Held it comes off, by finger or pen; a mouse just pulls. In the bar it changes its
  place among the others (the two names of the capsule change theirs with their halves), below it becomes
  a card with its first page. Only one is held at a time. The half it is held over is cleared
  and gets a field of paper with a line around it, 12dp from the edges and clear of the bars; the other half
  *is* the other target and shows the page that has made room, so it needs no field. Where nothing new
  comes, the pages only change places under it. Whoever cannot drag has "Links öffnen" and "Rechts öffnen"
  in the menu of the tab and as an action. Where there is no room for two, nothing is lifted.
- **A half without a notebook asks in its own place**, never in a dialog: one line in the serif, the open
  tabs and the latest notebooks as covers, a new one, and the way to all of them. Beside it one goes on
  writing. Back leads out the way one came in, and what lay there before is there again. The plus of the tab
  strip asks in the active half. While the keyboard is there for the search, the tools and page numbers
  that would lie on it are gone, and the page beside it stays as it is; a lower half gets room for the
  search from the upper one. Search in a notebook and the question take turns.
- What lies at an edge of the window takes its room from the half at that edge: one above the other the
  bar at the top belongs to the upper one, the toolbar at the bottom to the lower one. **The page panel is
  the exception:** side by side the desk ends where it begins, and both halves share what is left as the
  divider says. One above the other it lies beside both.
- **The pen goes first.** While it writes, no half moves, fades or goes: what was begun is written to its end
  on an opaque page, and the halves go on when the pen has rested for half a second.
- **What is pulled over the gap goes across.** In the same notebook it moves; into another one goes a copy, the original
  is at its place again as soon as the finger is over there, and a message says so ("Kopie in Mathe LK").
- A tick at every place where the divider can rest, a threshold where letting go would close a half.
- The notebook that is alone beside an open question cannot be pushed out of the window.
- Everything a finger can do here is offered to TalkBack as an action, and the arrow keys move the divider.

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
  paper label (title, page, "+" for a fresh page). Where the label is narrow the "+" stands above
  it with a rim of the same paper. Too small for a label, the title stands below or beside the page;
  whiteboards are shown whole and have no "+". A small page begins a little lower, its paper going
  on above it, so that no round corner cuts into its first line.
- Nothing cut off looks out around a label: the writing ends under it, the paper goes on. A page
  that is wider than high is shown over its whole width with its paper below, never a piece of it.
- The title comes first: too long for one line it gets two, hyphenated, and the page number makes
  room. In one cell it gets a little smaller before it is cut.
- Shelves: covers in the shape of a page, the name beneath, or beside when there is height for only
  one line of them. As many as fit without getting small, never stretched.
- Quick access: the tool pill of the editor. The new notebook is filled with ink; what does not fit
  goes in the order whiteboard, search, import.
- Every size gets a layout made for it. If something would be cut, floating in emptiness or below
  48dp, it is left out instead.
- Only what stays true: the page, not "2 hours ago".
- The press feedback has the shape of what is pressed. TalkBack hears the notebook and the page, and
  "New page in …" on the "+".
- An empty widget says in one line how it fills, and does it on a tap. Someone without a notebook
  gets the button for the first one, in the widget and in the sheet that asks for one.

## The welcome

Somebody who opens the app for the first time gets three things: an opening, a few questions, and a short tour. Whoever has the app already never meets them. They can be gone through again, all of it as somebody new sees it, from the news of the version that brought them and from the settings under "Debugging" (hold the number of the version for three seconds): what one answers then is stored nowhere (`SettingsRepository.rehearse`), no notebook is made but the one of the tour, and the app is as it was afterwards.

- **One idea: ink.** One body of liquid ink lies at the lower edge from the first frame to the last. It is what one touches first, the ground the one button lies on, and the way from one part to the next: it floods the window, and when it drains the next thing is there. It takes the colour one chooses. Everything else is paper and quiet.
- **Touch it before you read it.** The opening does nothing but wait until somebody pulls the ink up. The notebook of the questions answers everything one does: one's name stands on its label, one's signature on its first page. The tour happens on a real page, with one's own hand.
- **One question a page,** few large answers, always a good one chosen already. The chosen answer turns to ink, unfolds and says one sentence. The page slides, the notebook and the button stay.
- **Here things may move by themselves:** the ink swells, the lens wanders, the things float. They stop after a while without a touch, when the app is not in front, and never run anywhere else in the app. Everything of it is drawn by the frame clock of the ink (`InkWell`), without composing.
- "Remove animations" shows every state finished at once. Before Android 13 the ink is painted (`PaintedInk`) instead of shaded (`InkShader`); it does the same things and bends nothing.
- Nothing chosen here is lost or made twice: settings are written when one chooses, notebooks at the end, once.

## What is new

What a version brought is told in one place, `feature/news/News.kt`: the page "Neuerungen" of
the settings, the window that shows a feature and the steps after an update all follow from it. No
badge, no dot, no banner, no notification says that there is something new.

- A new version is one more `Release` at the top of `News.all`, with its texts in `strings_news.xml`
  in both languages. It can be written while the version is being made: nobody sees it before the app
  has that number. `NewsTest` fails when the version is raised without an entry.
- A `Feature` is something one notices. It has a name, one line that says what one gets from it (a
  row must be one glance), and two or three sentences on what to do and where it is, in the words of
  the app itself. Repairs and small things go into the one quiet line, `also`.
- The film of a feature is found by its id (`Scenes.of`). Without one the stage shows the icon of the
  feature on a sheet of paper, so a release never waits for a film.
- A film is decoration and must never end the app: whatever fails while it is painted or drawn, the
  icon takes its place, then a bare sheet, then the ground (`Show`). The stage is never empty either:
  from the first frame on there is a sheet, from which the film sets off once it is painted.
- Between two films, and from the end of one to its beginning, no page fades over the ground: that is
  grey. What lies in both stays opaque, a page beside others goes under them, one on top is pulled aside
  (`Show`). `FilmsTest` measures how much of the ground is seen through a change.
- The window follows from the room (`NewsForm`): narrow, it is a sheet almost as high as the screen
  with the stage in the upper half or a little less; wide, a window in the middle with the stage beside the
  words, or above them where the room is higher than wide. It does not change its size from step to
  step. One step says one thing: the version as a chip, the name in the serif, the text.
- A feature that one can go through oneself has a `Way`: its word is the one filled button then, and the quiet one
  leads on ("Weiter"), to the whole list ("Alle Neuerungen") or out ("Fertig"); to skip the rest there is the cross.
  The window is closed first, the steps after an update are noted as seen, and only then does the app go there.
- After an update the steps come once, by themselves (`UpdateNews`, `NewsAfterUpdate`): what has not
  been shown yet, the newest version first, whole versions within about six steps. They wait until the
  library is in front and nobody has touched anything for a second, and they never come after the
  first installation, over a notebook, or when the app was opened for something else. A tap closes them.

## Review checklist (run it on your screenshots before calling a screen done)

- Show it to somebody who has never seen it (or be that person): is there anything on it they do not need
  today? Is everything else one obvious step away, where "... anpassen" always is?
- Put your screenshot next to the specimen. Same calm? Same weights? Same amount of colour
  (almost none)?
- Exactly one filled/ink element that marks the main action or active state?
- Any coloured container, tinted icon circle, divider, outline or bold text? Remove it.
- Paddings on the 4dp grid and aligned across cards? Anything cramped or orphaned?
- Light **and** dark intentional? User colours still subtle?
- Works at 640dp and 412dp width and with long German words?
