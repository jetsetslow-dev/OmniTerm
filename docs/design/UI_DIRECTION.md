# OmniTerm UI direction

The visual system OmniTerm's Android app (and later its iOS app) is built on, and why. Written on
29 Nov 2026 from a design review that compared the UI of that time with three directions on the
Servers, Terminal, Monitor and Fleet screens, in light and dark. The maintainer chose direction A,
"Console", with the recommendations in section 7.

The question behind it (maintainer, 29 Nov 2026): the UI "feels very similar to other AI built
apps"; the aim is "a professional looking and easy to use one", keeping what is liked about the
current UI.

## 1. Summary

- **Recommendation: direction A, "Console".** Keep the structure, the flows and the dark, technical
  character. Replace the visual system: one calm accent, mono only for data, rows instead of cards,
  no rings, stripes, stat strips or eyebrow labels, real motion.
- It lands through the theme tokens and about a dozen shared components, so most screens change
  without a rewrite, and it moves to the iOS app as the same Compose code.
- The navigation does not need to change for this. Seven bottom tabs exceed Material's three to
  five, but that is a separate decision (question 2 in section 7), not a precondition.
- **Ship first:** the tab pager and motion tokens, in the release before this one. They fix the
  "abrupt" swipe and are the same in every direction.

The starting view (keep the structure, change the visual system through tokens and shared
components) holds up. The evidence adds two things: motion is missing almost entirely, and a few
tells sit in components rather than tokens (the card stripe, score rings, stat tiles, the button
style), so the shared-component phase matters as much as the token phase.

## 2. Research

### 2.1 Why AI-built apps look alike

The same causes come up across critiques:

- Models fall back to the most common pattern in their training data; nobody chose the look
  ([DEV](https://dev.to/alichherawalla/why-your-vibe-coded-app-looks-generic-and-how-to-fix-it-4c73),
  [Mowgli](https://mowgli.ai/blog/why-ai-built-apps-look-the-same)).
- Shared starter stacks and defaults (Tailwind, shadcn, Inter, Lucide on the web; stock Material
  roles on Android) produce a "template effect".
- Prompts describe features, not a visual system, so the generator fills the gap with defaults.
- The result is "fluent", not ugly, and nothing stands out (Von Restorff), per
  [HackerNoon](https://hackernoon.com/where-ai-generated-design-breaks-ux-laws).

The tells named most often, with the sources that name them:

| Tell | Named by |
|---|---|
| Near-black with a neon accent; cyan-on-dark; purple/indigo gradients | Mowgli #12 and #1; Impeccable anti-pattern guide |
| A coloured bar down one side of a rounded box | Impeccable craft floor ("any colour or state"); Impeccable detector "side-tab"; Hallmark "side-stripe card" |
| Hero-metric template: big number, small label, a row of stats | Impeccable craft floor; Mowgli #5 |
| Identical rounded cards; cards as the lazy container; nested cards | Impeccable; Mowgli #6; Hallmark "card-in-card"; ux-skill |
| Monospace as a costume for "technical" | Impeccable craft floor; Mowgli ban list |
| Progress rings and sparklines standing in for content | Impeccable craft floor |
| Small uppercase eyebrow labels above headings | Impeccable (a ban), Mowgli #9, Hallmark |
| Icon in a tinted tile on every card; equal feature tiles | Mowgli #7, ux-skill, Impeccable |
| Uniform padding, radius and height so nothing leads | Spot the slop #4, ux-skill |
| No motion, or the same fade on everything | Spot the slop #6, Mowgli #15 |
| Default type with no opinion (Inter, Roboto, system) | Spot the slop #1, Mowgli #3 |

Most of these sources are blogs, wikis and tool docs: informed opinion, not studies. The one study
quoted (HackerNoon) reports raw AI screens had the highest cognitive load and 63% task success.

For Android specifically, the "all apps look the same" complaint is aimed at stock Material You
(tonal lavender containers, identical shapes)
([Android Police](https://www.androidpolice.com/everything-i-hate-about-material-you/)). OmniTerm
does not have that problem; it has the "neon terminal" variant of the AI look.

### 2.2 What professional tools in this space do well (principles, no brand)

- **Grey by default, colour for exceptions.** The high-performance HMI practice behind ISA-101 shows
  normal states in neutral greys and spends colour on abnormal states and alarms, paired with text
  or shape for colour-blind operators
  ([control.com](https://control.com/technical-articles/going-gray/),
  [Inductive Automation](https://docs.inductiveautomation.com/docs/7.9/visualization-and-dashboards/understanding-components/high-performance-hmi-techniques)).
- **Status = icon + shape + colour + label**, never colour alone
  ([Carbon status indicators](https://www.carbondesignsystem.com/patterns/status-indicator-pattern)).
- **Density is value per time and space**, judged against expert users; speed counts as much as
  pixels ([M. Ström, UI density](https://mattstromawn.com/writing/ui-density/)).
- **Lists for homogeneous items, cards for distinct objects.** Material's own guidance marks cards
  for a homogeneous list as a "Don't" ([Material cards](https://m1.material.io/components/cards.html)).
- **Tabular figures for numbers that line up**; monospace for code, paths and terminal text, not
  for prose or labels ([Maersk](https://designsystem.maersk.com/content/numbers/monospaced-numbers/),
  [EU data viz guide](https://data.europa.eu/apps/data-visualisation-guide/fonts-for-numbers)).
- **Summary first, detail on tap**: one row per host for triage, status first, one or two key
  numbers, details behind a tap (a synthesis; no single source compares lists and cards for infra).
- **Restraint**: one accent, one button style per role, one icon family at one weight.

### 2.3 Platform guidance

- Navigation bar: three to five destinations on compact widths; a rail on wide screens
  ([Compose navigation bar](https://developer.android.com/develop/ui/compose/components/navigation-bar),
  [layout and nav patterns](https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-and-nav-patterns)).
- Motion tokens, read from androidx `MotionTokens.kt` / `StandardMotionTokens.kt`:
  durations Short1–4 = 50/100/150/200 ms, Medium1–4 = 250/300/350/400 ms, Long1–2 = 450/500 ms;
  standard easing `(0.2, 0, 0, 1)`, emphasized decelerate `(0.05, 0.7, 0.1, 1)`, emphasized
  accelerate `(0.3, 0, 0.8, 0.15)`; standard spatial spring damping 0.9, stiffness 700 (fast 1400,
  slow 300); effects springs damping 1.0, stiffness 1600 (fast 3800, slow 800).
- Tabs that swipe: a `HorizontalPager` under the tab row, with the indicator driven by
  `currentPage + currentPageOffsetFraction`
  ([Pager in Compose](https://developer.android.com/jetpack/compose/layouts/pager)). Nested pagers
  hand the gesture to the outer pager at the inner one's edge, which matches today's "subtabs, then
  the next top-level tab" behaviour in `AppViewModel.swipeNavigate`.

## 3. Audit

Method: device screenshots of every screen from 22 to 24 Nov 2026 (all five themes), and the theme
and shared-component code of that time. No emulator or build. The screenshots were taken against
the repository's test fixtures; they are not kept in the repository.

### 3.1 Where it comes from

`ui/theme/Color.kt` says the palette and the primitives were "ported from `nexuscomplete.jsx` (the
React prototype)", and `OmniComponents.kt` says the same for its components. The prototype's
neon-on-navy look, Oxanium display face and mono-everything styling carried over intact. The look
is the prototype's default, never a decision taken for OmniTerm, which is exactly the pattern the
critiques describe.

### 3.2 Tells found, with evidence

| # | Tell | Screenshot | Code and scale |
|---|---|---|---|
| 1 | Neon cyan + magenta on navy-black; magenta and lavender tints on Light | Servers (Dark), Fleet dashboard (Light) | `OmniColors.cyan #00E5FF`, `purple #D500F9`; status `accent #E23AFF` used for gauges, per-core bars, SYM key |
| 2 | Coloured bar down every rounded card | Servers (Dark), Fleet dashboard (Light), VPN tunnels (Dark) | `OmniCard(leftAccent=…)` 82 uses; 113 `OmniCard` calls |
| 3 | Stat strips (hero metrics); Fleet tiles repeat its own header | Servers (Dark), Fleet dashboard (Light) | `OmniStatBox` 13 uses |
| 4 | Monospace as costume; sci-fi display face | all; nav labels on Servers, `RUN ON 0 HOSTS` on Fleet broadcast | `OmniFonts.mono` 217 refs incl. `OmniBottomNav`, `OmniButton`, `OmniTag`; Oxanium for titles and wordmark |
| 5 | Everything a card, cards in cards | `docs/assets/screenshot-files.png` (older accent), Fleet broadcast (Dark), Monitor (Light) | Files rows, Fleet broadcast box, Monitor panels |
| 6 | Progress rings as decoration | Servers (score + countdown), Monitor (two rings in one header) | `ScoreRing`, `RefreshCountdown` (8 uses) |
| 7 | Uppercase tracked eyebrows | Monitor (CPU UTILISATION, PER-CORE, MEMORY OCCUPANCY), the history chart (7-DAY HISTORY) | `SectionHeader` 11 sp, 1.5 sp tracking; `OmniStatBox` label 1.1 sp |
| 8 | Tinted pill buttons in many colours | Term (OPEN/BG/SPLIT/INPUT/OPT/DISC in cyan, magenta, grey, red), Servers on Light (lavender host actions) | `OmniButton` 76 uses: mono bold, 12% tint, 35% border |
| 9 | Icon-tile grid | Tools (Dark) | `ToolsScreen` `LazyVerticalGrid(GridCells.Fixed(2))` |
| 10 | Tiny text and uniform spacing | everywhere: 9.5 sp labels beside 30 sp numbers | `fontSize = 9.sp/10.sp` in 101 places; `OmniTextSize` 10–14 sp; 10 dp padding throughout |
| 11 | Almost no motion | maintainer: "tab swiping feels abrupt" | `swipeTabs` fires once at 96 dp and swaps; no pager, no `AnimatedContent`, no `animate*AsState`; two `AnimatedVisibility` in the whole UI (`SystemSpecsView`) |

Smaller findings:

- **Scroll hint chips** ("↓ More below") float over content in magenta or lavender
  (Monitor, Light); they read like debug overlays. A fading edge or nothing is standard.
- **Clipped tabs** with no affordance ("Lo…" in Monitor, "Netw…" in Containers).
- **Search field squeezed** to two lines by four icons and the FAB in one row (Servers).
- **The wordmark takes the top bar on every screen**, so no screen shows its own name.
- **Contrast to re-check:** the Dark `muted` token `#5F7B9E` measures 3.96:1 on the Dark card
  surface `#131B29`; its doc comment promises 4.5:1 for text. Card borders (`#1E2D44` on `#131B29`)
  are 1.24:1, so cards rely on tone and border at once.
- **Accent hue space is boxed in.** The host palette holds blue to pink; status holds green, amber,
  orange, red and cyan ("running"). A new accent can only be teal/cyan (shared with "running") or a
  neutral ink. That is why A and C use teal and B uses ink.
- **iOS parity:** body text uses `FontFamily.Default`, which is Roboto on Android and San Francisco
  on iOS. Bundling the UI face is the only way the two apps look the same.

### 3.3 What is good and stays

- Status colour discipline: red/green/amber only mean state, per-theme sets with 4.5:1 (7:1 in High
  Contrast), `StatusColorGuardTest` stopping raw colours.
- Host identity palette that avoids status hues; hosts identified by ID.
- Real, dense data (per-core load, mounts, network rates). Nothing invented.
- JetBrains Mono for addresses, values and the terminal; the terminal colour schemes (xterm, light
  ANSI tuned for contrast, Solarized, High Contrast Dark).
- Navigation, screens and flows; the landscape rail; 48 dp nav targets; edge-to-edge; five themes.
- Tokens are already centralised (`OmniColors`, `OmniStatusColors`, `OmniTheme`, `Omni*`
  components), so a token change propagates.

## 4. Directions

All three keep: the screens, flows and (for A and B) the seven tabs; status meanings; the host
palette (as an identity swatch, not a stripe); JetBrains Mono and the colour schemes in the
terminal; Light, Dark (very dark grey), AMOLED (pure black), High Contrast Light and Dark; dynamic
colour as an option. Contrast was computed with the WCAG 2.1 formula (`python3 -I`); every text
colour below is at least 4.5:1 on every surface it sits on, bars and outlines at least 3:1.

### 4.1 Shared motion system (all directions)

| Use | Spec |
|---|---|
| Press, toggle, colour change | 100 ms, standard `(0.2, 0, 0, 1)`; effects spring (damping 1.0, stiffness 1600) |
| Expand, collapse, chip select | 200 ms standard |
| Tab and sub-tab change, next tab | `HorizontalPager`; page and indicator follow the finger; settle 300 ms emphasized decelerate `(0.05, 0.7, 0.1, 1)` after a release, 300 ms standard after a tap |
| Jump across several tabs | fade-through: out 90 ms accelerate, in 210 ms decelerate (no sliding past every page) |
| Bottom-bar destination (tap) | fade-through, 210 ms |
| Sheets and dialogs | enter 400 ms emphasized decelerate, exit 200 ms emphasized accelerate |
| List insert, remove, reorder (sort by CPU/memory) | `Modifier.animateItem()`, spatial spring (0.9, 700) |
| Live metric values | numbers never tween; bars ease width over 200 ms; charts append without redrawing |
| Remove animations / iOS Reduce Motion | 120 ms crossfade or instant |

No bounce or overshoot on colour or opacity; no decorative motion.

### 4.2 Direction A: Console (recommended)

**Idea.** Keep the dark, technical character; drop the neon and the costume.

**Type.** UI: **Public Sans** (OFL 1.1). Data: **JetBrains Mono** (OFL 1.1, already shipped), tabular
figures. Oxanium retires. Scale (sp): screen title 20/26 semibold; row name 16/22 semibold; section
heading 14/20 semibold, sentence case; body 14/20; label 12/16 medium; data 12–14 mono; big value
30 mono; floor 11.

**Colour.**

| Role | Dark | Light |
|---|---|---|
| Background | `#0F1316` | `#F5F7F8` |
| Surface (rows) / raised / high | `#151A1E` / `#1B2126` / `#222930` | `#FFFFFF` / `#ECEFF1` / `#E3E7EA` |
| Hairline / outline | `#252C32` / `#5F6B75` (3.2:1) | `#DFE4E7` / `#7E8992` (3.3:1) |
| Text / secondary / muted | `#E4E9EC` 13.3:1 / `#9BA6AE` 6.6 / `#828D96` 4.8 | `#151A1E` 15.2 / `#4C5761` 6.4 / `#5F6A73` 4.8 |
| Accent (selection, focus, primary) | `#4FC1BE` 7.5, text on it `#0F1316` | `#00716F` 5.1, text on it white 5.9 |
| Accent container / on it | `#18302F` / `#8FDCD9` 8.9 | `#D8EEED` / `#00403F` 9.6 |
| OK / warning / error | `#4CCB82` 7.9 / `#E7B24A` 8.4 / `#F2716F` 5.7 | `#1D7A44` 4.6 / `#8A5B00` 5.1 / `#C0282E` 5.1 |
| Normal bar / track | `#7F8A93` on `#2A3238` 3.7 | `#6E7983` on `#DCE1E4` 3.4 |

(Ratios are the minimum over background, surface and raised surface.) AMOLED: background and bars
`#000000`, surfaces `#0A0D0F`/`#111518`, same text and status (all ≥ 5.4:1, outline 3.4:1). High
Contrast keeps today's 7:1 sets; only type, shape and spacing change there. Host colours keep their
dark and light tones (all ≥ 5.0:1 on these surfaces).

**Rules.** One accent; status colours only for state; host colour only on the square swatch; normal
bars grey, warning/critical colour past 70/85%. Status uses shape too: a dot for online, icons for
warning and offline, plus words ("Offline 2 h").

**Shape.** 4 badges, 6 keys, 8 chips/buttons/fields, 16 FAB and sheets. Lists are full-bleed rows
with hairlines, no radius.

**Density.** 4 dp grid, steps 4/8/12/16/24, gutter 16. Host row 76–96 dp (today ~150). A Compact
setting can drop it to ~64 dp later.

**Surfaces.** Hairlines and one tone step. Shadows only on FAB and menus. Never border + tint +
shadow on one element.

**Icons.** Material Symbols Outlined (Apache-2.0), weight 400, 20 dp; filled only on the selected
tab. One family everywhere.

**Screens in the mockup.** Servers: title + "5 of 6 online"; filter chips with counts replace the
stat strip; rows with swatch, name, tunnel badge, latency, address, Terminal and Files icons, a
menu, and four inline metrics. Term: one session bar replaces app bar + host card + button row
(about six more terminal lines); Disconnect, keep-awake and alerts in its menu; quiet keys with a
latched Ctrl in the accent. Monitor: host bar with "updated 3 s ago" instead of rings; hairline
sections; 12 cores in two columns; memory as one stacked bar; the 7-day history on the screen with
1d/7d/30d. Fleet: targets as removable chips; one filled "Run on 3 hosts"; outputs collapsed to
one line each.

**Effort (relative).** Theme layer M (palettes for five themes, type scale, fonts, shapes, spacing
and motion tokens). Shared components M+ (row, swatch, status mark, section header, button roles,
badge, nav, tab row with pager, metric bar). Screens M (Servers, Fleet dashboard, Tools grid → list,
Term header, Files rows, Monitor). Overall **1×**.

**Risks.** Lowest of the three. Dynamic colour still works (the accent comes from the scheme).
Public Sans adds roughly 0.2–0.3 MB (two to four static weights, or one variable file).

### 4.3 Direction B: Ink

**Idea.** A quiet instrument: greys for everything, colour only when something needs you.

**Type.** UI: **Atkinson Hyperlegible Next** (OFL 1.1, Braille Institute; designed for
legibility). Data: **Atkinson Hyperlegible Mono** (OFL 1.1). Terminal stays JetBrains Mono (box
drawing). Scale: title 22/28 bold, section 13/18 bold, body 15/22, row name 15.5/20, data 12–13.5,
floor 12.

**Colour.**

| Role | Dark | Light |
|---|---|---|
| Background / surface / raised | `#131312` / `#1A1A19` / `#222221` | `#F4F4F1` / `#FFFFFF` / `#EAEAE6` |
| Hairline / outline | `#2A2A28` / `#6B6B66` (3.3) | `#E2E2DD` / `#85857F` (3.4) |
| Text / secondary / muted | `#ECECE8` 13.4 / `#A6A6A0` 6.5 / `#8A8A85` 4.6 | `#1A1A18` 14.5 / `#55554F` 6.2 / `#6A6A64` 4.5 |
| Accent = ink | `#ECECE8`, text on it `#131312` | `#1A1A18`, text on it white |
| Running (info) | `#7CC3C6` 8.0 | `#246B70` 5.1 |
| OK / warning / error | `#5DC98C` 7.7 / `#E2B355` 8.2 / `#F07A72` 5.9 | `#1B7038` 5.1 / `#8C5A00` 4.9 / `#B3261E` 5.4 |

AMOLED: `#000000` with surfaces `#0B0B0A`/`#141413` (muted 5.3:1, outline 3.4:1).

**Shape.** 2–4 dp everywhere; Add moves to the top bar (no FAB). **Density.** Table rows of 54 dp
with right-aligned CPU, Mem and Ping columns and group headers; densest. **Surfaces.** White sheets
on a warm grey page (Light), one tone step (Dark). **Icons.** Material Symbols Outlined 400.
**Motion.** Shared system, 200 ms page settles.

**Effort.** Theme M+, components L, screens M+. Overall **1.5×**.

**Risks.** An ink accent fights dynamic colour (turn dynamic colour off for B, or let it tint only
the accent). Grouping and columns change the Servers layout; quick actions move to a long-press
menu (one more tap to SSH). Can read as plain; most "enterprise".

### 4.4 Direction C: Material

**Idea.** Native Android: Material 3 components, tonal surfaces, a five-tab bar.

**Type.** **Roboto Flex** (OFL 1.1, bundled so iOS matches) + JetBrains Mono. The Material type
scale unchanged.

**Colour.** Material roles from a teal seed, set by hand so nothing turns lavender. Dark: surface
`#0F1514`, containers `#171D1C`/`#1B2120`/`#252B2A`, primary `#80D5D2` (8.5), on-primary
`#003735`, secondary container `#334B4A` / `#CCE8E6` (7.2), outline `#899391`. Light: surface
`#F5FAF9`, containers `#EFF5F3`/`#E9EFED`/`#E3E9E8`, primary `#006A67` (5.3), secondary container
`#CCE8E6` / `#051F1F` (13.3), outline `#6F7977`. Status: dark `#6BD49A`/`#E9BC5B`/`#FFB4AB`, light
`#1B6D3E`/`#7D5700`/`#BA1A1A` (all ≥ 5.2:1).

**Shape.** Material scale: 8 chips, 12 cards, 16 FAB and grouped lists, full pills for buttons and
segmented controls. **Density.** Material defaults; least dense. **Surfaces.** Tonal elevation.
**Icons.** Material Symbols Rounded 400, 24 dp. **Motion.** Material motion scheme springs.

**Navigation.** Five tabs (Servers, Fleet, Term, Files, More). Monitor and Containers open from a
host; Tools sits under More.

**Effort.** Theme S (roles map 1:1), components L (swap custom `Omni*` for Material components),
screens XL (navigation change, every navigation test). Overall **2×+**.

**Risks.** Most likely to look like every other Material app, which is the maintainer's complaint in
another form. On iOS the shared UI will feel like an Android app. The navigation change touches
flows shaped by many rounds of use.

### 4.5 Risks that apply to every direction

- **Accessibility.** Denser rows must reflow at 130% and 200% font scale (wrap metrics to a second
  line; never clip). Keep 48 dp targets even where the visual is 36 dp. Status always has an icon or
  word besides colour.
- **Five themes.** Each direction ships five palettes plus dynamic colour; the screenshot sweep
  covers all five per screen.
- **Terminal.** Unaffected: its palette is separate (`TerminalColors.kt`). Only the session bar and
  key row around it change.
- **Tests.** Keep test tags; `StatusColorGuardTest` and the contrast tests extend to the new
  tokens. Screenshot baselines are retaken once per phase.
- **iOS.** Theme and components must live in code that moves to `commonMain` (no Android-only APIs
  in tokens). Bundled fonts via Compose resources; Material Symbols as vector resources. iOS keeps
  its own OS behaviours (edge-swipe back, safe areas, Reduce Motion).

### 4.6 As built: tokens and the terminal audit (phase 1)

The tokens live in `ui/theme` of the shared code: `OmniPalette.kt` (one palette per theme, mapped
onto Material's roles and the status colours), `Type.kt` (the scale above, built from two font
families), `Shape.kt`
(radii and the spacing steps), `OmniMotion.kt` (section 4.1), `TerminalColors.kt` and
`OmniMaterialTheme.kt`, which puts them on a screen, and `Fonts.kt` (Android loads the font files from
resources, iOS the same files from its bundle). The Android app adds `Theme.kt` (dynamic colour). `ThemeContrastTest`
checks every role pair of every theme.

Changes from the table in 4.2, found by checking text on all four surfaces (the table measured three):

| Theme | Role | Design | Built | Why |
|---|---|---|---|---|
| Dark, AMOLED | muted text | `#828D96` | `#869199` | 4.34:1 on the highest surface |
| Dark, AMOLED | outline | `#5F6B75` | `#67737E` | 2.69:1 on the highest surface |
| Light | muted text | `#5F6A73` | `#5E6871` | 4.45:1 on the highest surface |
| Light | OK green | `#1D7A44` | `#1C7642` | 4.31:1 on the highest surface |
| Light | outline | `#7E8992` | `#79858E` | 2.87:1 on the highest surface |
| AMOLED | highest surface | (not given) | `#181D21` | a third step after `#0A0D0F` and `#111518` |

Bars sit on the page (Material's `surface` is the background), rows are `surfaceContainer`, fields
`surfaceContainerHigh`, keys and pressed rows `surfaceContainerHighest`. Console has one accent:
`secondary` is `primary`, and "running" (`status.info`) is the accent too. Normal metric bars are a
grey `bar` role; the warning and critical colours start past 70 and 85 %. A milder alarm
(`caution`) is the warning colour, and the second, neutral ink (`status.accent`) is the secondary
text colour. High Contrast keeps its 7:1 colours; only type, shape and spacing change there.

**Terminal colour audit.** Every scheme Settings offers, with the app theme's own scheme in each
theme. Contrast is WCAG 2.1 against the scheme's background; ANSI is the lowest of colours 1 to 15
(colour 0, black, is drawn on coloured cells). The find highlight is the warning colour at 40 % over
the background, with the default text on it. Bold text keeps its colour and is drawn heavier, so it
needs no colour of its own; the terminal has no selection colour (text is copied from a dialog).

| Scheme | App theme | Background | Text | Cursor | Lowest ANSI 1–15 | Text on a find highlight |
|---|---|---|---|---|---|---|
| App theme | Dark | `#0B0E10` | 14.3 | 8.9 | 5.42 (red) | 5.7 |
| App theme | AMOLED | `#000000` | 15.5 | 9.7 | 5.88 (red) | 6.5 |
| App theme | Light | `#FFFFFF` | 17.5 | 5.8 | 4.56 (bright cyan) | 9.5 |
| App theme | High Contrast Light | `#FFFFFF` | 21.0 | 9.4 | 7.02 (magenta) | 10.3 |
| App theme | High Contrast Dark | `#000000` | 21.0 | 16.7 | 7.37 (bright black) | 7.9 |
| Omni Dark | any | `#000000` | 14.0 | 13.7 | 5.88 (red) | 5.9 |
| Light | any | `#FFFFFF` | 17.7 | 6.0 | 4.56 (bright cyan) | 9.6 |
| Solarized | any | `#002B36` | 12.3 | 4.7 | 1.00 (bright black) | 5.3 |
| Matrix | any | `#050805` | 16.2 | 14.7 | 5.63 (red) | 6.6 |
| Solarized Light | any | `#FDF6E3` | 12.1 | 5.0 | 1.00 (bright white) | 6.0 |
| Gruvbox | any | `#282828` | 13.0 | 13.0 | 4.50 (bright red) | 4.8 |
| Nord | any | `#2E3440` | 11.2 | 6.2 | 4.50 (red) | 4.5 |
| Dracula | any | `#282A36` | 13.4 | 13.4 | 4.50 (bright black) | 5.1 |
| Catppuccin | any | `#1E1E2E` | 12.4 | 13.0 | 4.54 (bright black) | 4.5 |
| *Before: xterm on the old Dark* | Dark | `#0A0E15` | 12.9 | 12.6 | 2.29 (bright black) | 5.2 |

- **Dark terminals** (the app theme's Dark and AMOLED, Omni Dark, Matrix) keep xterm's colours except
  three that fell below 4.5:1: red `#CD0000` (3.3) → `#F14C4C`, magenta `#CD00CD` (4.1) → `#D25FD2`,
  bright black `#4D4D4D` (2.3) → `#828D96`, same hues.
- **Light** (the scheme and the app theme's Light): bright green `#10893E` (4.497) → `#0F823B`, bright
  yellow `#9A7100` (4.43) → `#916A00`; white and bright white stay greys, as text in them vanished.
- **High Contrast Dark**: bright black `#949494` (6.9) → `#999999`; every colour is now 7:1 or more.
- **High Contrast Light** used Light's set (4.4 to 7.2:1); it now has its own, every colour 7:1 or more.
- **Solarized trades contrast by design** and keeps its canonical sixteen: red 3.25, blue 4.08,
  magenta 3.30, bright red 3.26, bright green 2.79, bright yellow 3.37, bright magenta 3.43, and bright
  black is the background itself (1.0). The renderer lifts any text below 2.5:1 on its cell, so
  nothing disappears, but Solarized is the scheme to avoid for low vision.
- **Default per theme against the new surfaces**: Dark's terminal is `#0B0E10`, a step below the page
  `#0F1316` (1.04:1, enough to read as its own pane without a border); AMOLED's is black like its page;
  Light's is white on the `#F5F7F8` page. The cursor is the theme's accent.
- **Around the terminal**: the session bar and the extra-keys row sit on the page (bars = background);
  keys are one tone up with a hairline edge, labels in mono Medium, and a latched Ctrl, Alt or Shift
  takes the accent's container with an accent edge. FN, NAV and SYM switch layers and are drawn as
  quiet keys like the rest (they were permanent amber and magenta fills).
- **Solarized Light** keeps Solarized's canonical sixteen (MIT, Ethan Schoonover) on the light base
  tones (`#FDF6E3`/base3 background, `#073642`/base02 foreground, `#586E75`/base01 cursor): the same
  low-glare, low-contrast trade as Solarized Dark.
- **Gruvbox, Nord, Dracula, Catppuccin** use their published palettes (Gruvbox: morhetz, MIT;
  Nord: Arctic Ice Studio / Sven Greb, MIT; Dracula: Zeno Rocha / Dracula Theme, MIT;
  Catppuccin Mocha: Catppuccin, MIT). Colours lifted for contrast: Gruvbox red `#CC241D` → `#DD6C67`,
  blue `#458588` → `#61989A`, purple `#B16286` → `#BD7B99`, bright black `#928374` → `#9A8C7E`,
  bright red `#FB4934` → `#FB533F`, foreground `#EBDBB2` → `#FBF1C7`; Nord red `#BF616A` → `#CF888F`,
  purple `#B48EAD` → `#B590AF`, bright black `#4C566A` → `#969CA7`, foreground `#D8DEE9` → `#F1F3F7`;
  Dracula bright black `#6272A4` → `#8390B7`; Catppuccin bright black `#585B70` → `#838695`,
  foreground `#CDD6F4` → `#D8DFF7`. Coloured backgrounds keep the published colours.
- **Sources and licences**: xterm's colours (MIT/X11 licence, Thomas Dickey's xterm); Solarized (MIT,
  Ethan Schoonover); Gruvbox (MIT, morhetz); Nord (MIT, Arctic Ice Studio); Dracula (MIT, Dracula
  Theme); Catppuccin (MIT, Catppuccin); Omni Dark, Matrix and the light, Console and High Contrast
  sets are OmniTerm's own, tuned from xterm's hues. The terminal draws with the bundled JetBrains
  Mono (SIL Open Font License 1.1), the same face the rest of the app uses for code and values.

### 4.7 As built: shared components, screens, states (phases 2–4)

Landed together (Dec 11) on top of phase 1, as one PR. The shared layer in
`OmniComponents.kt` now carries the phase-2 kit: `OmniBadge` (tonal, 4 dp, no border) replacing
`OmniTag`; `OmniActionButton` with Material button roles (Filled, Tonal for `small`, Text,
Destructive) replacing `OmniButton` at every call site (status colours ride `containerColor`
with a readable content tone); `MetricBar` (label + value + optional percent bar) replacing
`OmniStatBox` and `MiniMetric`; `IdentitySwatch` (host colour, square, on the swatch only) and
`StatusMark` (dot plus its word); sentence-case `SectionHeader`; the bottom nav fills the
selected destination's pill. Retired everywhere: `OmniCard`'s `leftAccent` stripe (78 sites —
host colour no longer runs down a card edge), the health `ScoreRing` (now `HealthScoreText` in
its band colour) and the `RefreshCountdown` ring (now `UpdatedAgoText`; the ring was its last
user, so `ProgressRing` went with it).

Screens (phase 3) follow the 4.2 mockup shapes: Tools is a hairline list, not an icon grid;
Monitor's host bar reads "Updated N s ago" and its per-core meters sit two to a row; Fleet's
duplicate stat tiles are gone (the summary status line is the one totals surface), broadcast
targets show as removable chips, and results are one-line hairline rows; Servers opens with a
title + online count, status filter chips carry the counts the stat strip used to, and host
rows are hairline rows with swatch, plain health number, Terminal/Files header icons and
inline `MetricBar`s (the SSH/SFTP/Docker/Ping card buttons moved to the header icons and the
existing action sheet); Files rows (files, shares, transfers, bookmarks) are hairline rows in
the ShareBrowser pattern with protocol/host colour on swatches; Term has one session bar —
the host row plus a visible picker and a session-actions menu carrying every former header
chip's action and content description verbatim (Disconnect included, destructive and last).
Later in December the actions that fit became buttons above the terminal again; the menu keeps the rest.

States and polish (phase 4): shared `EmptyState`/`LoadingState` replace blank lists (Wake-on-
LAN targets, alert rules, credential profiles, SSH keys, Monitor services, Fleet outputs);
font-scale fixes where labels clipped at 200% (app bar grows with its text, bottom-nav labels
ellipsise, terminal `KeyCap`s grow past 34dp and ellipsise, the transfers count badge sizes to
its text); `animateItem()` list motion on the keyed lists (hosts, files, transfers, outputs,
processes, services — processes/services gained stable keys via `uniqueItems`).

Deviations, recorded honestly: Monitor's memory gauge keeps its tagged `GaugeBar` (already the
single stacked bar; a `MetricBar` would duplicate the used/total line); Files' banners and
toolbar stay cards (transient surfaces, not list rows); the RefreshCountdown replacement is
text-only. Screenshot baselines: the Roborazzi sheets draw raw tokens, so they do not cover
these components; device validation for this phase is the surface stress, theme tour at
1.0/1.3/2.0, the touched areas' suites, and the crash smoke.

## 5. Recommendation

**A, Console.** Why:

1. It answers the actual complaint: every tell in section 3.2 is removed, yet the app still
   looks like the one they like (dark, technical, data-forward).
2. It is the cheapest and lowest-risk path, because it works through the tokens and shared
   components that already exist, and it leaves navigation alone.
3. It takes B's two best rules (colour only for meaning; rows, not cards) without B's plainness or
   its larger layout changes.
4. It survives the iOS move intact: bundled fonts, token objects in common code, Compose motion.

C is not recommended as a whole, but its components are worth borrowing where they fit A: the
Material tab row with a pager, segmented buttons, switches, the search bar.

## 6. Build plan

The UI work lands before the iOS app, so the iOS app is built once, on the new system.

| Phase | Ships | Contents |
|---|---|---|
| 0 | The release before (shipped) | `HorizontalPager` under every tab row with the indicator following the page; nested pagers hand over at edges; motion tokens object; fade-through for far jumps and the bottom bar; Remove animations honoured. Direction-independent. |
| 1 | UI PR, commit 1 | Tokens: five palettes, type scale with bundled fonts (drop Oxanium), shape scale, spacing scale, motion tokens, in `ui/theme`, free of Android-only APIs so they move to `commonMain` unchanged. Contrast tests extended. |
| 2 | UI PR | Shared components: `HostRow`, `IdentitySwatch`, `StatusMark` (dot, icon, word), `SectionHeader` (sentence case), button roles (filled, tonal, text, icon) replacing `OmniButton`, `Badge` replacing `OmniTag`, `OmniBottomNav` and tab row restyled, `MetricBar`. Retire `leftAccent`, `OmniStatBox`, ring visuals, scroll-hint chips. |
| 3 | UI PR | Screens: Servers, Fleet (dashboard tiles → status line), Tools (grid → list), Term (session bar, keys), Files (rows), Monitor (sections, history on screen), then dialogs and editors. Screenshot sweep per theme after each. |
| 4 | UI PR | Empty, loading and error states; list motion; font-scale checks at 130% and 200%; README screenshots and `docs/assets` refreshed. |

Validation per phase: device screenshots in all five themes at default and 200% font scale, the
existing device suites, and an on-device look before reporting done.

Consistency with iOS: the iOS PR consumes the same theme and component code. Anything platform-
specific (system back, insets, haptics) goes behind `expect/actual`, never into the tokens.

## 7. Decisions (maintainer, 29 Nov 2026: "use recommendations")

Each question was asked with its options; the recommended one was taken.

1. **Which direction?** A, Console. (B, Ink and C, Material were the others.)
2. **Seven tabs in the bottom bar?** Keep seven, restyled. (Five plus More, or five with Monitor
   and Containers inside a host, were the others.)
3. **Health score on the Servers list?** A plain number, coloured only when low. (Keep the ring,
   or hide it unless degraded, were the others.)
4. **Quick actions on each server?** Terminal and Files icons, with the rest in the row's menu.
   (Keep the SSH, SFTP, Docker and Ping buttons, or a menu only, were the others.)
5. **The OMNITERM wordmark in the top bar?** The top bar shows the screen's name; the wordmark and
   the Oxanium display face retire.
6. **Fonts?** Bundled, identical on Android and iOS, about 0.3 MB. (System fonts, Roboto on
   Android and San Francisco on iOS, were the other.)

## 8. Licences

| Asset | Licence | Status |
|---|---|---|
| JetBrains Mono | OFL 1.1 | shipped today |
| Oxanium | OFL 1.1 | shipped today; retires in A, B and C |
| Public Sans (A) | OFL 1.1 | `google/fonts` `ofl/publicsans` |
| Atkinson Hyperlegible Next and Mono (B) | OFL 1.1 | `ofl/atkinsonhyperlegiblenext`, `ofl/atkinsonhyperlegiblemono` |
| Roboto Flex (C) | OFL 1.1 | `ofl/robotoflex` |
| Material Symbols | Apache 2.0 | GPL-3.0 compatible |

OFL fonts ship as separate font files with their licence text, as JetBrains Mono and Oxanium do
today (`THIRD_PARTY_NOTICES.md`). Not proposed: Inter and Geist (named as AI defaults), IBM Plex
(another company's brand face, though OFL).

## 9. Sources

- P. Bakaus, Impeccable design skill: `reference/craft-floor.md` ("Refuse" list) and
  `reference/android.md`, https://github.com/pbakaus/impeccable
- Why every AI-built app looks the same: 15 tells and fixes, https://mowgli.ai/blog/why-ai-built-apps-look-the-same
- K. Canatselis, Spot the slop, https://world.hey.com/kostac/spot-the-slop-a-ui-designer-s-guide-to-fixing-ai-defaults-4c448c9c
- How to detect AI slop in your design, https://github.com/Laith0003/ux-skill/wiki/How-to-detect-AI-slop-in-your-design
- Hallmark banned anti-patterns, https://instagit.com/Nutlope/hallmark/hallmark-banned-anti-patterns.md
- Where AI-generated design breaks UX laws, https://hackernoon.com/where-ai-generated-design-breaks-ux-laws
- Why your vibe-coded app looks generic, https://dev.to/alichherawalla/why-your-vibe-coded-app-looks-generic-and-how-to-fix-it-4c73
- Everything I hate about Material You, https://www.androidpolice.com/everything-i-hate-about-material-you/
- M. Ström, UI density, https://mattstromawn.com/writing/ui-density/
- Going gray: a new HMI standard, https://control.com/technical-articles/going-gray/
- High-performance HMI techniques, https://docs.inductiveautomation.com/docs/7.9/visualization-and-dashboards/understanding-components/high-performance-hmi-techniques
- Carbon status indicator pattern, https://www.carbondesignsystem.com/patterns/status-indicator-pattern
- Compose navigation bar, https://developer.android.com/develop/ui/compose/components/navigation-bar
- Layout and navigation patterns, https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-and-nav-patterns
- Material cards (legacy guidance), https://m1.material.io/components/cards.html
- Pager in Compose, https://developer.android.com/jetpack/compose/layouts/pager
- androidx `compose/material3/.../tokens/MotionTokens.kt` and `StandardMotionTokens.kt`, https://github.com/androidx/androidx
- Monospaced numbers, https://designsystem.maersk.com/content/numbers/monospaced-numbers/
- Fonts for numbers, https://data.europa.eu/apps/data-visualisation-guide/fonts-for-numbers
- Font licences: https://github.com/google/fonts (`ofl/` folders)
