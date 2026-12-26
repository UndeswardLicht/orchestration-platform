# Adaptive UI

How the LTP web UI adapts to phones, tablets and desktops, to orientation, zoom and text size, and how
this is checked. The mockups, with three device variants of every screen and a component library, are in
[mockups/ltp-adaptive-ui-mockups.pdf](mockups/ltp-adaptive-ui-mockups.pdf).

Related: [front-end architecture](../frontend/architecture.md) (styling, components),
[user flows](../frontend/user-flows.md).

## Devices and how the layout changes

The layout depends on the **width** in CSS pixels, not on the device type, so a phone held sideways, a
narrow desktop window and a zoomed browser all get the layout that fits their width. Mantine's
breakpoints (in `em`, so they follow the user's text size):

| Breakpoint | From | What changes |
|---|---|---|
| base | 0 | One column; lists as cards; navigation behind the burger button; touch-sized controls |
| `xs` | 36em (576 px) | Form fields and facts two per row; the user's name and role in the header |
| `sm` | 48em (768 px) | Side navigation (220 px) always visible; scenario list and per-second list as tables; version list beside the script; tiles four per row |
| `md` | 62em (992 px) | Runs, live runs, segments, workers and audit entries as tables; run facts three per row |
| `lg`, `xl` | 75em, 88em | Content grows; no further change |

| Device variant | Viewport | Tested by |
|---|---|---|
| Phone | 360 × 740 | every e2e test (`mobile-360`) |
| Phone, landscape (19.5:9) | 844 × 390, touch | layout checks (`phone-landscape-844`) |
| Tablet | 768 × 1024 | every e2e test (`tablet-768`) |
| Tablet, landscape (4:3) | 1024 × 768, touch | layout checks (`tablet-landscape-1024`) |
| Desktop | 1280 × 800 | every e2e test (`desktop-1280`) |
| Desktop at 200 % browser zoom | 640 × 400 CSS px at 2× density | layout checks (`desktop-zoom-200`) |
| Desktop, dark theme | 1280 × 800, `prefers-color-scheme: dark` | layout checks (`dark-1280`) |
| Desktop with doubled text size | 1280 × 800, browser default font 32 px | layout checks (`large-text-1280`) |

**Responsive grid.** Mantine `AppShell` (header, navigation, main), `SimpleGrid` with column counts per
breakpoint (`cols={{ base: 1, xs: 2, md: 3 }}`), `Group` rows that wrap, and `Stack` columns. Pages that show
a table on wide screens show the same data as cards on narrow ones (`useMediaQuery`), so no table ever
scrolls sideways on a phone. The layout is rebuilt live when the window is resized or the device turned.

**Relative units.** Mantine sizes, spacing and fonts are `rem` (numbers given to Mantine props, such as
the 220 px navigation width, are converted to `rem` by Mantine); breakpoints are `em`; our CSS modules use
`rem`, `em` and `ch`. Pixels remain only for borders and two small gaps.

## Touch targets

On a touch screen (`pointer: coarse`) and on any screen narrower than 768 px, every control is at least
**44 × 44 px** (WCAG 2.5.5): buttons, inputs and selects, icon buttons, the burger, navigation links,
pagination, and links that stand on their own (back links, runs and scenarios in lists). The rule is in
one place, [`web/src/styles/touch.module.css`](../web/src/styles/touch.module.css), attached to Mantine's
components in `theme.ts`; it sets Mantine's size variables, so text and icons stay centred. Number fields
hide their 17 px up/down arrows there; the phone's numeric keyboard replaces them. With a mouse on a wide
screen, the compact desktop sizes stay.

Links inside a sentence keep the height of the line, as WCAG allows. The size is in `rem`, so with larger
system text the targets grow too.

## Zoom, text size, orientation

- **Browser zoom** to 200 % reflows into the tablet and phone layouts; nothing is cut or overlaps, and no
  page scrolls sideways.
- **System or browser text size**: everything in `rem` grows with it, and the `em` breakpoints move with it,
  so large text gets the narrower layout it needs; tested with Chrome's default font size set to 32 px.
- **Orientation**: landscape is a wider viewport; the layout follows the width. Tested on a phone
  (844 × 390) and a tablet (1024 × 768) with touch input.
- The viewport meta tag (`width=device-width, initial-scale=1.0`) does not block zooming.

## Colour, contrast, typography

| | Rule | Where |
|---|---|---|
| Palette | Mantine's colours; primary indigo; one colour per status (gray queued, blue running, green completed, red failed, yellow cancelling, orange cancelled, grape lost) | `theme.ts`, `runs/StatusBadge.tsx` |
| Contrast | Text at least 4.5:1 (WCAG 2.1 AA) on every background, in both themes: primary shade 7 for filled buttons, dimmed text gray 7 / dark 1, error red 9 / red 4, badge and alert-title text in the theme's text colour, darker toast text; the code editor stays light in both themes | `theme.ts`, `styles/theme.module.css`; checked by axe on every page, in the light theme and in the dark theme (`dark-1280`) |
| Typography | System font stack; sizes xs–xl in `rem`; headings h1–h4 | Mantine theme |
| Themes | Light and dark, following the system setting (`prefers-color-scheme`) | `AppProviders.tsx` |
| Images | The app has no raster images; charts are SVG (Recharts) and scale without distortion | `runs/PerSecond.tsx`, `LiveOverviewPage.tsx` |

The same palette, type scale and components are used at every size; only the arrangement changes.

## Navigation

- From 768 px: a side navigation, always visible.
- Below 768 px: the burger button in the header opens the same navigation; it closes after a choice.
- Every page except the login is inside the layout, so the navigation is one tap away everywhere,
  including on error and "not found" pages.

## Mockups

[`mockups/ltp-adaptive-ui-mockups.pdf`](mockups/ltp-adaptive-ui-mockups.pdf), A3 landscape:

| Part | Contents |
|---|---|
| Cover | Device variants, how to read the pages, contents |
| Screens S01–S22 | Every page at phone, tablet and desktop size, labelled with ID, name, purpose and address |
| States T01–T08 | Navigation open, loading, empty, form errors, server error toast, confirmation dialog, not found, delete a target |
| Orientation O01–O03 | Phone and tablet in landscape |
| Dark theme D01–D02 | Run and scenario pages in the dark theme |
| Component library L01–L08 | Colours, typography, buttons, form fields, status badges, messages, navigation, data display; each interactive element in its states (default, hover, keyboard focus, pressed, disabled, loading, error, active), at desktop and phone size and in the dark theme |

The PDF is generated from the working app, so it cannot drift from the code:

```
cd web
npm run mockups      # starts Vite if needed; writes adaptive-ui/mockups/ltp-adaptive-ui-mockups.pdf
```

The generator is [`web/mockups/mockups.gen.ts`](../web/mockups/mockups.gen.ts) (Playwright with the e2e fake
API); the component library page is [`web/src/mockups/ComponentSheet.tsx`](../web/src/mockups/ComponentSheet.tsx).
Figma can import the PDF (each page becomes a frame) if an editable file is wanted.

## Tests

[`web/e2e/responsive.spec.ts`](../web/e2e/responsive.spec.ts) opens about 30 page states and checks each
one on all eight projects of [`playwright.config.ts`](../web/playwright.config.ts):

| Check | What fails it |
|---|---|
| No horizontal scrolling | Any page wider than the viewport |
| Badges readable | A badge whose text is cut or has its background's colour |
| Touch targets ≥ 44 × 44 px | Any visible control smaller (touch or narrow layouts; inline links in sentences excepted) |
| Navigation reachable | "Runs" not reachable in the main navigation (directly or through the burger) |
| WCAG 2 AA (axe) | Contrast, names, roles, labels |

Run: `cd web && npx playwright test e2e/responsive.spec.ts`.

## Criteria

Legend: ✅ met · ◐ partly · ✗ not done

### Minimum

| Criterion | | Where | How to verify |
|---|---|---|---|
| Phone, tablet, desktop | ✅ | [Devices](#devices-and-how-the-layout-changes); every e2e test at 360, 768, 1280 px | `npx playwright test` |
| Portrait and landscape, aspect ratios | ✅ | Layout by width; landscape projects 19.5:9 and 4:3 | `phone-landscape-844`, `tablet-landscape-1024`; mockups O01–O03 |
| Correct display when resolution and orientation change, nothing overlaps | ✅ | No-horizontal-scrolling check on every page and project; live re-layout on resize | `responsive.spec.ts` |
| Relative units | ✅ | `rem`, `em`, `ch` ([units](#devices-and-how-the-layout-changes)) | `web/src/styles/*.css`, `theme.ts` |
| Browser zoom and system text size | ✅ | 200 % zoom and doubled text size projects | `desktop-zoom-200`, `large-text-1280` |
| Fonts, icons, images scale without distortion | ✅ | Text in `rem`; charts in SVG; no raster images | mockups S08, D01 |
| Touch targets ≥ 44 px | ✅ | [Touch targets](#touch-targets) | touch-target check in `responsive.spec.ts` |
| Contrast WCAG 2.1 AA, readability on every background | ✅ | [Colour and contrast](#colour-contrast-typography); axe on every page in the light and the dark theme | axe check, `dark-1280` |
| Consistent palette and typography | ✅ | One Mantine theme for every size | mockups L01, L02 |
| Responsive grid | ✅ | AppShell, SimpleGrid, wrapping rows, table ↔ cards | mockups S02–S22 |
| Blocks scale with the width | ✅ | Column counts per breakpoint | mockups, any page at 3 sizes |
| Main navigation always available | ✅ | [Navigation](#navigation) | navigation check in `responsive.spec.ts`; mockup T01 |
| **Document:** mockups (Figma / XD / PDF) | ✅ | [PDF](mockups/ltp-adaptive-ui-mockups.pdf), generated from the app | `npm run mockups` |
| Clear labels for pages and components | ✅ | Every PDF page: ID, name, purpose, address; every variant: device, size, input | PDF |
| 3 variants for different devices | ✅ | Phone, tablet, desktop for every screen; landscape in addition | PDF S01–S22 |
| Library of reusable components | ✅ | PDF L01–L08 from `ComponentSheet.tsx` | PDF |
| States of interactive elements | ✅ | Default, hover, focus, pressed, disabled, loading, error, active; page states T01–T08 | PDF L03, L04, L07, T01–T08 |

### Maximum

| Criterion | | What is done | Gap |
|---|---|---|---|
| 4K, ultrawide, foldable, smartwatch | ✗ | Layout works by width from 320 px up | Test projects for those sizes; a maximum content width for ultrawide |
| Device detection (density, orientation, aspect ratio) | ◐ | Media queries for width, pointer type (touch) and colour scheme | A hook that exposes density, orientation and aspect ratio |
| Design system | ◐ | Mantine theme + our components + the component library in the PDF | A documented design-token page |
| Light and dark theme | ◐ | Both, following the system; both pass the contrast check | A switch in the UI |
| SVG icons | ✗ | Charts are SVG; the UI uses text labels | Tabler icons (SVG) |
| User display settings (scale, colour scheme) | ✗ | Browser zoom and system settings are honoured | Settings in the UI |
| Layout rebuilt on resize | ✅ | `useMediaQuery` and CSS breakpoints react live | |
| One-hand use, bottom tab bar | ✗ | Navigation behind the burger at the top | Bottom tab bar on phones |
| Keyboard does not cover inputs | ◐ | Browser scrolls the focused field into view | Check with the virtual keyboard open |
