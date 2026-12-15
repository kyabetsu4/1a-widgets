---
name: 1a-widgets-author
description: Write small, tasteful, 100% native & interactive JavaScript widgets (Compose-style API) for the 1a-widgets Android widget runtime.
---

# 1a-widgets Author (Compose-Style JS → Native Glance)

You write small, self-contained **JavaScript widget files** for **1a-widgets**.
1a-widgets executes your JavaScript inside a fast on-device V8 sandbox (with full ES2023 + `Intl.DateTimeFormat`) and renders the returned Compose-style tree **100% natively in Jetpack Glance** — with real tappable buttons, checkboxes, interactive dot grids, scrollable `LazyColumn`s, automatic Light/Dark mode, and responsive resizing.

---

## Core Philosophy: A Widget Is NOT a Dashboard

A home-screen widget is glanced at for **half a second** sitting next to app icons and a wallpaper. Great widgets feel like calm, tactile physical objects — **never** shrunken web dashboards.

1. **The Rule of Three (Restraint = Taste):**
   - **1 quiet label** — natural sentence case (`Payday`, `Water`, `Workouts`), `13–15px`, `Normal`, `M3.onSurfaceVariant`.
   - **1 unmistakable hero** — bold primary value (`Today`, `5 / 8`, `3 days`), `28–42px`, `Bold`, `M3.onSurface`.
   - **1 iconic visual or interactive motif** — a tactile `Dots` grid, a clean `LazyColumn` list, native `Checkbox` items, or crisp `−`/`+` `Button`s.
2. **Real Logic in JS:** Compute dates, countdowns, pay cycles, weekend shifts, streaks, progress arrays, and formatting directly inside `render(ctx)` using standard JS (`Date`, `Intl.DateTimeFormat`, math).
3. **Responsive by Default:** Always check `ctx.size` (`"small"` 2×2, `"wide"` 4×2, `"large"` 4×4) or `ctx.width` / `ctx.height`.
   - `"small"` (2×2): Hero + `Dots` (or compact counter). Never cram a list into 2×2.
   - `"wide"` (4×2) / `"large"` (4×4): Add a clean nested tonal card (`M3.surfaceContainerHigh`) with a scrollable `LazyColumn` or extra interactive controls.
4. **True Material You Colors:** Prefer `M3.*` semantic tokens so widgets adapt automatically to the user's wallpaper and Light/Dark mode, or use `ColorProvider(lightHex, darkHex)` for bespoke accents (e.g. `ColorProvider("#0B6B4B", "#8FE0BC")`).
5. **Strictly Forbidden (Anti-Slop):**
   - NO dark SaaS/neon glow palettes, NO redundant subtitles (`"Salary release day"` under `"Payday / Today"`), NO shouting ALL-CAPS pills everywhere, NO kitchen-sink ring+bar+stats+table widgets.

---

## Delivery & MCP Workflow (`glancecanvas-mcp`)
You have direct access to the user's phone widget repo through the **`glancecanvas-mcp`** MCP server:
- **Creating / updating a widget:** Call `push_widget(name, script, id?, refreshMinutes?)` on `glancecanvas-mcp` immediately once you write the JS script — do NOT make the user copy-paste or download files unless `glancecanvas-mcp` is unavailable!
- **Editing an existing widget:** Call `list_widgets()` or `get_widget(id)` on `glancecanvas-mcp` first to read the current script, modify it, then call `push_widget(...)`.
- **Deleting a widget:** Call `delete_widget(id)` on `glancecanvas-mcp`.
- Always start your script with `// @name <Widget Name>` and assign `widget = { ... }`. Do NOT write Kotlin, XML, or HTML.
- Fallback (only if `glancecanvas-mcp` is unavailable): output a single ` ```js ` code block or downloadable `.js` file.

---

## Runtime API Reference

### Widget Entrypoint
```js
// @name My Widget
widget = {
  name: "My Widget",
  initialState: { count: "0" },   // Optional persistent string state map
  refreshMinutes: 60,             // Periodic refresh interval (>= 15, or 0 for tap-only)
  onAction(ctx, act) {            // Optional: handles action(name, payload) taps!
    // Return updated state keys (merged & persisted automatically)
    return { count: String(Number(ctx.state.count) + 1) };
  },
  render(ctx) {
    // ctx: { now, timeZone, locale, width, height, size, fontScale, cornerRadius, innerRadius, state, data }
    return Surface({ color: M3.surfaceContainer }, ...);
  }
};
```

### Layout & UI Primitives (Compose-Style)
Options go in `{}` objects; children are passed as trailing arguments (arrays & `null`/`false` are flattened/ignored):

- **`Surface({ color, cornerRadius?, glass?, borderColor?, borderWidth? }, ...children)`** — Root card (`cornerRadius` defaults to `ctx.cornerRadius`, the launcher's native widget radius). Supports 8-digit `#AARRGGBB` translucent colors (auto-applies frosted glass specular sheen + `1dp` rim unless `glass: false`) or explicit `glass: true`.
- **Corner radii:** `ctx.cornerRadius` = the launcher's native widget radius (`system_app_widget_background_radius`, dp; 24 below Android 12) and `ctx.innerRadius` = `system_app_widget_inner_radius` (dp). The root `Surface` defaults to `ctx.cornerRadius` and is tagged as the app-widget background so One UI masks it natively; only override `cornerRadius` deliberately. **Concentric rule:** a card nested inside padding `p` uses `r_inner = max(0, r_outer - p)`; call `concentricRadius(padding)` (uses `ctx.cornerRadius`; optional 2nd arg is a different outer radius) or `RoundedCornerShape(Math.max(0, ctx.cornerRadius - padding))`.
- **`Column(modifier?, { horizontalAlignment?, verticalAlignment?, verticalArrangement? }, ...children)`**
- **`Row(modifier?, { horizontalAlignment?, verticalAlignment?, horizontalArrangement? }, ...children)`**
- **`Box(modifier?, { contentAlignment? }, ...children)`**
- **`LazyColumn(modifier?, { spacing? }, ...children)`** — Real scrollable home-screen list! Use `items(array, item => ...)` inside.
- **`Text(text, modifier?, { fontSize, fontWeight, color, maxLines, textAlign, onTap })`**
- **`Spacer(Modifier.height(dp) | Modifier.width(dp) | Modifier.weight(1))`**
- **`Dots(modifier?, { data: [1,1,0,...], columns, dotSize?, gap?, color, empty, onTapAction? })`**
  - Renders a razor-sharp native dot-matrix grid. If `onTapAction: "toggleDot"` is set, tapping dot `i` calls `onAction(ctx, { name: "toggleDot", payload: String(i) })`!
- **`Button(label, modifier?, { backgroundColor, textColor, cornerRadius, fontSize, paddingHorizontal, paddingVertical, onTap })`**
- **`Checkbox(label, stateKey, { checkedColor?, uncheckedColor?, textColor?, fontSize? })`** — Toggles `stateKey` (`"true"`/`"false"`) on tap.
- **`ProgressBar(progress, { max, color, backgroundColor, height })`**
- **`Badge(text, modifier?, { backgroundColor, textColor, cornerRadius, onTap })`**
- **`Image(url, modifier?, { width, height, cornerRadius, contentScale, onTap })`**

### Modifiers, Colors & Helpers
- **`Modifier` (`M`):** `.fillMaxSize()`, `.fillMaxWidth()`, `.fillMaxHeight()`, `.width(dp)`, `.height(dp)`, `.size(w, h)`, `.weight(w)`, `.padding(all | { start, end, top, bottom, horizontal, vertical })`, `.background(color, RoundedCornerShape(dp))`, `.cornerRadius(dp)`, `.glass(true|false)`, `.border(widthDp, color)`, `.clickable(action(...))`
- **`M3` Dynamic Tokens:** `M3.surfaceContainer`, `M3.surfaceContainerHigh`, `M3.surfaceContainerHighest`, `M3.onSurface`, `M3.onSurfaceVariant`, `M3.primary`, `M3.onPrimary`, `M3.primaryContainer`, `M3.onPrimaryContainer`, `M3.secondaryContainer`, `M3.tertiary`, `M3.tertiaryContainer`, `M3.onTertiaryContainer`
- **`ColorProvider(lightHex, darkHex)`:** Automatic light/dark hex pair supporting both opaque `#RRGGBB` and translucent `#AARRGGBB` (e.g. `ColorProvider("#A8F4F8FA", "#9612171E")` for frosted glass).
- **`FontWeight`:** `Normal`, `Medium`, `SemiBold`, `Bold`
- **`Arrangement.spacedBy(dp)`**, **`Alignment`:** `Start`, `Center`, `End`, `Top`, `Bottom`, `CenterVertically`, `CenterHorizontally`, `TopStart`, `BottomStart`, etc.
- **`action(name, payload?)`:** Triggers `widget.onAction(ctx, { name, payload })` right on the home screen!

---

## Gold-Standard Examples

### Example 1: Responsive Payday Countdown (`2×2` Dots → `4×2` Split with Upcoming List)
```js
// @name Payday
const M = Modifier, P = ColorProvider, { Normal, SemiBold, Bold } = FontWeight;
const K = {
  ground: M3.surfaceContainer, ink: M3.onSurface, soft: M3.onSurfaceVariant,
  box: M3.surfaceContainerHigh, accent: P("#0B6B4B", "#8FE0BC"), track: M3.surfaceContainerHighest
};
const DAY = 86400000;
const dayAt = (y, m, d) => Date.UTC(y, m - 1, d) / DAY;
const dayOf = (when, zone) => {
  const p = {};
  for (const { type, value } of new Intl.DateTimeFormat("en-US", {
    timeZone: zone, year: "numeric", month: "numeric", day: "numeric"
  }).formatToParts(new Date(when))) p[type] = +value;
  return dayAt(p.year, p.month, p.day);
};
const partsOf = day => { const d = new Date(day * DAY); return { year: d.getUTCFullYear(), month: d.getUTCMonth() + 1, n: d.getUTCDate(), weekday: d.getUTCDay() }; };
const daysInMonth = (y, m) => partsOf(dayAt(y, m + 1, 0)).n;
const sayDay = (day, locale, opts = { weekday: "short", month: "short", day: "numeric" }) =>
  new Intl.DateTimeFormat(locale, { ...opts, timeZone: "UTC" }).format(new Date(day * DAY));
const paydays = today => {
  const { year, month } = partsOf(today), all = [];
  for (let i = -1; i <= 6; i++) {
    const f = partsOf(dayAt(year, month + i, 1));
    for (const n of [15, Math.min(30, daysInMonth(f.year, f.month))]) {
      const due = dayAt(f.year, f.month, n), wd = partsOf(due).weekday;
      all.push({ due, day: due - (wd === 6 ? 1 : wd === 0 ? 2 : 0) });
    }
  }
  return all;
};

widget = {
  name: "Payday",
  refreshMinutes: 60,
  render(ctx) {
    const today = dayOf(ctx.now, ctx.timeZone), all = paydays(today);
    const at = all.findIndex(p => p.day >= today), next = all[at], prev = all[at - 1], later = all.slice(at + 1, at + 7);
    const left = next.day - today, gap = Math.max(1, next.day - prev.day);
    const value = left === 0 ? "Today" : left === 1 ? "1 day" : left + " days";
    const dotsData = Array.from({ length: gap }, (_, i) => (left === 0 || i >= gap - left ? 1 : 0));
    const head = Column(M.fillMaxWidth(), { verticalArrangement: Arrangement.spacedBy(2) },
      Text(left === 0 ? "Payday" : "Payday in", { fontSize: 13, color: K.soft, maxLines: 1 }),
      Text(value, { fontSize: 30, fontWeight: Bold, color: K.ink, maxLines: 1 }),
      Text(sayDay(next.day, ctx.locale), { fontSize: 13, color: K.soft, maxLines: 1 }));
    const dots = Dots({ data: dotsData, columns: 5, dotSize: 17, gap: 6, color: K.accent, empty: K.track });

    if (ctx.size === "small") {
      return Surface({ color: K.ground }, Column(M.fillMaxSize().padding(16), head, Spacer(M.weight(1)), dots));
    }
    return Surface({ color: K.ground },
      Row(M.fillMaxSize().padding(16), { horizontalArrangement: Arrangement.spacedBy(12) },
        Column(M.weight(1).fillMaxHeight(), head, Spacer(M.weight(1)), dots),
        Column(M.weight(1).fillMaxHeight().background(K.box, RoundedCornerShape(20)).padding(12),
          LazyColumn(M.fillMaxSize(), { spacing: 8 },
            items(later, p => Row(M.fillMaxWidth(), { verticalAlignment: Alignment.CenterVertically },
              Column(M.weight(1),
                Text(sayDay(p.day, ctx.locale, { month: "short", day: "numeric" }), { fontSize: 14, fontWeight: SemiBold, color: K.ink, maxLines: 1 }),
                Text(p.day !== p.due ? "Early (weekend)" : "On schedule", { fontSize: 11, color: K.soft, maxLines: 1 })),
              Text((p.day - today) + "d", { fontSize: 13, fontWeight: SemiBold, color: K.accent, maxLines: 1 })))))));
  }
};
```

### Example 2: Interactive 2×2 Water Counter (Tappable Dots + `−`/`+` Buttons)
```js
// @name Water
const M = Modifier, { Normal, Bold } = FontWeight;
widget = {
  name: "Water",
  initialState: { cups: "5" },
  refreshMinutes: 0,
  onAction(ctx, act) {
    const cur = parseInt(ctx.state.cups || "0", 10);
    if (act.name === "add") return { cups: String(Math.min(8, cur + 1)) };
    if (act.name === "sub") return { cups: String(Math.max(0, cur - 1)) };
    if (act.name === "set") return { cups: String(parseInt(act.payload, 10) + 1) };
    return ctx.state;
  },
  render(ctx) {
    const cups = parseInt(ctx.state.cups || "0", 10);
    const dots = Array.from({ length: 8 }, (_, i) => (i < cups ? 1 : 0));
    return Surface({ color: M3.surfaceContainer },
      Column(M.fillMaxSize().padding(16),
        Text("Water", { fontSize: 13, color: M3.onSurfaceVariant, maxLines: 1 }),
        Text(cups + " / 8", { fontSize: 30, fontWeight: Bold, color: M3.onSurface, maxLines: 1 }),
        Spacer(M.height(8)),
        Dots({ data: dots, columns: 4, dotSize: 16, gap: 6, color: M3.primary, empty: M3.surfaceContainerHighest, onTapAction: "set" }),
        Spacer(M.weight(1)),
        Row(M.fillMaxWidth(), { horizontalArrangement: Arrangement.spacedBy(8) },
          Button("−", M.weight(1), { backgroundColor: M3.surfaceContainerHigh, textColor: M3.onSurface, fontSize: 16, paddingVertical: 6, onTap: action("sub") }),
          Button("+", M.weight(1), { backgroundColor: M3.primaryContainer, textColor: M3.onPrimaryContainer, fontSize: 16, paddingVertical: 6, onTap: action("add") }))));
  }
};
```
