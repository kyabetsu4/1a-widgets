package com.glancecanvas.schema

object DefaultBlueprints {

    const val DEFAULT_WIDGET_ID = "payday"

    fun starterWidgets(): List<WidgetBlueprint> = listOf(
        paydayJsWidget(),
        waterTrackerJsWidget()
    )

    fun expressiveSample(id: String = DEFAULT_WIDGET_ID): WidgetBlueprint =
        paydayJsWidget(id)

    fun paydayJsWidget(id: String = DEFAULT_WIDGET_ID): WidgetBlueprint = WidgetBlueprint(
        id = WidgetBlueprint.slugify(id),
        name = "Payday",
        refreshIntervalMinutes = 60,
        widthDp = 160,
        heightDp = 160,
        script = """
            // @name Payday
            // 15th & 30th (Feb: last day). Weekend shifts to Friday before.
            const M = Modifier, P = ColorProvider, { Normal, SemiBold, Bold } = FontWeight;
            const K = {
              ground: M3.surfaceContainer,
              ink: M3.onSurface,
              soft: M3.onSurfaceVariant,
              box: M3.surfaceContainerHigh,
              accent: P("#0B6B4B", "#8FE0BC"),
              track: M3.surfaceContainerHighest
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
            const partsOf = day => {
              const d = new Date(day * DAY);
              return { year: d.getUTCFullYear(), month: d.getUTCMonth() + 1, n: d.getUTCDate(), weekday: d.getUTCDay() };
            };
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
                const today = dayOf(ctx.now, ctx.timeZone);
                const all = paydays(today);
                const at = all.findIndex(p => p.day >= today);
                const next = all[at], prev = all[at - 1], later = all.slice(at + 1, at + 7);
                const left = next.day - today;
                const gap = Math.max(1, next.day - prev.day);
                const value = left === 0 ? "Today" : left === 1 ? "1 day" : left + " days";
                const date = sayDay(next.day, ctx.locale);
                const dotsData = Array.from({ length: gap }, (_, i) => (left === 0 || i >= gap - left ? 1 : 0));

                const head = Column(M.fillMaxWidth(), { verticalArrangement: Arrangement.spacedBy(2) },
                  Text(left === 0 ? "Payday" : "Payday in", { fontSize: 13, fontWeight: Normal, color: K.soft, maxLines: 1 }),
                  Text(value, { fontSize: ctx.size === "small" ? 30 : 34, fontWeight: Bold, color: K.ink, maxLines: 1 }),
                  Text(date, { fontSize: 13, fontWeight: Normal, color: K.soft, maxLines: 1 })
                );

                const dotGrid = Dots({
                  data: dotsData,
                  columns: 5,
                  dotSize: ctx.size === "small" ? 17 : 15,
                  gap: 6,
                  color: K.accent,
                  empty: K.track
                });

                if (ctx.size === "compact") {
                  return Surface({ color: K.ground, cornerRadius: 20 },
                    Column(M.fillMaxSize().padding(10), { horizontalAlignment: Alignment.CenterHorizontally, verticalArrangement: Arrangement.Center },
                      Text("Payday", { fontSize: 10, color: K.soft, maxLines: 1 }),
                      Text(left === 0 ? "Now" : left + "d", { fontSize: 22, fontWeight: Bold, color: K.accent, maxLines: 1 })
                    )
                  );
                }

                if (ctx.size === "strip") {
                  return Surface({ color: K.ground, cornerRadius: 22 },
                    Row(M.fillMaxSize().padding({ horizontal: 16, vertical: 10 }), { verticalAlignment: Alignment.CenterVertically, horizontalArrangement: Arrangement.spacedBy(12) },
                      Column(M.weight(1),
                        Text(left === 0 ? "Payday" : "Payday in", { fontSize: 11, color: K.soft, maxLines: 1 }),
                        Text(value + " • " + date, { fontSize: 18, fontWeight: Bold, color: K.ink, maxLines: 1 })
                      ),
                      Badge(left === 0 ? "Today" : left + "d", { backgroundColor: K.box, textColor: K.accent })
                    )
                  );
                }

                if (ctx.size === "small") {
                  return Surface({ color: K.ground },
                    Column(M.fillMaxSize().padding(16),
                      head,
                      Spacer(M.weight(1)),
                      dotGrid
                    )
                  );
                }

                const upcomingList = Column(
                  M.weight(1).fillMaxHeight().background(K.box, RoundedCornerShape(20)).padding(12),
                  LazyColumn(M.fillMaxSize(), { spacing: 8 },
                    items(later, p => {
                      const n = p.day - today;
                      return Row(M.fillMaxWidth(), { verticalAlignment: Alignment.CenterVertically },
                        Column(M.weight(1),
                          Text(sayDay(p.day, ctx.locale, { month: "short", day: "numeric" }), { fontSize: 14, fontWeight: SemiBold, color: K.ink, maxLines: 1 }),
                          Text(p.day !== p.due ? "Early (weekend)" : "On schedule", { fontSize: 11, color: K.soft, maxLines: 1 })
                        ),
                        Text(n + "d", { fontSize: 13, fontWeight: SemiBold, color: K.accent, maxLines: 1 })
                      );
                    })
                  )
                );

                return Surface({ color: K.ground },
                  Row(M.fillMaxSize().padding(16), { horizontalArrangement: Arrangement.spacedBy(12) },
                    Column(M.weight(1).fillMaxHeight(),
                      head,
                      Spacer(M.weight(1)),
                      dotGrid
                    ),
                    upcomingList
                  )
                );
              }
            };
        """.trimIndent()
    )

    fun waterTrackerJsWidget(id: String = "water-tracker"): WidgetBlueprint = WidgetBlueprint(
        id = WidgetBlueprint.slugify(id),
        name = "Water",
        refreshIntervalMinutes = 0,
        widthDp = 160,
        heightDp = 160,
        script = """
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
                if (ctx.size === "compact") {
                  return Surface({ color: M3.surfaceContainer, cornerRadius: 20 },
                    Column(M.fillMaxSize().padding(10).clickable(action("add")), { horizontalAlignment: Alignment.CenterHorizontally, verticalArrangement: Arrangement.Center },
                      Text("Water", { fontSize: 10, color: M3.onSurfaceVariant, maxLines: 1 }),
                      Text(cups + "/8", { fontSize: 20, fontWeight: Bold, color: M3.primary, maxLines: 1 })
                    )
                  );
                }
                if (ctx.size === "strip") {
                  return Surface({ color: M3.surfaceContainer, cornerRadius: 22 },
                    Row(M.fillMaxSize().padding({ horizontal: 14, vertical: 10 }), { verticalAlignment: Alignment.CenterVertically, horizontalArrangement: Arrangement.spacedBy(10) },
                      Column(M.weight(1),
                        Text("Water", { fontSize: 11, color: M3.onSurfaceVariant, maxLines: 1 }),
                        Text(cups + " / 8 cups", { fontSize: 18, fontWeight: Bold, color: M3.onSurface, maxLines: 1 })
                      ),
                      Button("−", { backgroundColor: M3.surfaceContainerHigh, textColor: M3.onSurface, fontSize: 15, paddingHorizontal: 12, paddingVertical: 6, onTap: action("sub") }),
                      Button("+", { backgroundColor: M3.primaryContainer, textColor: M3.onPrimaryContainer, fontSize: 15, paddingHorizontal: 12, paddingVertical: 6, onTap: action("add") })
                    )
                  );
                }
                const dots = Array.from({ length: 8 }, (_, i) => (i < cups ? 1 : 0));
                return Surface({ color: M3.surfaceContainer },
                  Column(M.fillMaxSize().padding(16),
                    Text("Water", { fontSize: 13, fontWeight: Normal, color: M3.onSurfaceVariant, maxLines: 1 }),
                    Text(cups + " / 8", { fontSize: 30, fontWeight: Bold, color: M3.onSurface, maxLines: 1 }),
                    Spacer(M.height(8)),
                    Dots({ data: dots, columns: 4, dotSize: 16, gap: 6, color: M3.primary, empty: M3.surfaceContainerHighest, onTapAction: "set" }),
                    Spacer(M.weight(1)),
                    Row(M.fillMaxWidth(), { horizontalArrangement: Arrangement.spacedBy(8) },
                      Button("−", M.weight(1), { backgroundColor: M3.surfaceContainerHigh, textColor: M3.onSurface, fontSize: 16, paddingVertical: 6, onTap: action("sub") }),
                      Button("+", M.weight(1), { backgroundColor: M3.primaryContainer, textColor: M3.onPrimaryContainer, fontSize: 16, paddingVertical: 6, onTap: action("add") })
                    )
                  )
                );
              }
            };
        """.trimIndent()
    )

    fun expressiveSampleJson(id: String = DEFAULT_WIDGET_ID): String =
        BlueprintJson.encodeToString(WidgetBlueprint.serializer(), expressiveSample(id))
}

object GeminiSystemPrompt {
    val TEXT: String = """
You are a 1a-widgets Android Widget Author.
Write a single, self-contained JavaScript widget for 1a-widgets (an Android app that runs JS in an on-device V8 sandbox and renders the returned UI tree 100% natively in Jetpack Glance).

OUTPUT RULES:
- Output ONLY a single ```js code block (no extra prose needed unless asked).
- Do NOT use React, HTML, CSS, DOM APIs, fetch(), or imports.
- Define a global `widget = { ... }` object with a `// @name ...` comment on line 1.

WIDGET STRUCTURE:
```js
// @name My Widget
const M = Modifier, P = ColorProvider, { Normal, Medium, SemiBold, Bold } = FontWeight;

widget = {
  name: "My Widget",
  initialState: { count: "0" }, // optional string map persisted across taps
  refreshMinutes: 60,           // 0 = tap-only, >=15 = periodic refresh
  onAction(ctx, act) {          // optional: handles action(name, payload) taps
    const n = parseInt(ctx.state.count || "0", 10);
    if (act.name === "inc") return { count: String(n + 1) };
    return ctx.state;
  },
  render(ctx) {
    return Surface({ color: M3.surfaceContainer },
      Column(M.fillMaxSize().padding(16),
        Text("Counter", { fontSize: 13, color: M3.onSurfaceVariant, maxLines: 1 }),
        Text(ctx.state.count || "0", { fontSize: 32, fontWeight: Bold, color: M3.onSurface, maxLines: 1 }),
        Spacer(M.weight(1)),
        Button("+1", M.fillMaxWidth(), { onTap: action("inc") })
      )
    );
  }
};
```

CONTEXT (`ctx`):
- `ctx.now` (epoch ms), `ctx.timeZone`, `ctx.locale`, `ctx.width` (dp), `ctx.height` (dp), `ctx.size` ("compact" | "strip" | "small" | "wide" | "large"), `ctx.fontScale`, `ctx.cornerRadius` / `ctx.innerRadius` (native launcher widget radii in dp; root `Surface` defaults to `ctx.cornerRadius`; concentric rule `r_inner = max(0, r_outer - padding)` via `concentricRadius(padding)`), `ctx.state` (object of strings), `ctx.data` (object of strings).

UI PRIMITIVES:
- `Surface({ color, cornerRadius?, glass?, borderColor?, borderWidth? }, ...children)` (supports `#AARRGGBB` translucent glass surfaces; `glass: true` adds specular sheen + 1dp rim, auto-enabled for translucent `#AARRGGBB` unless `glass: false`)
- `Column(modifier?, { horizontalAlignment?, verticalAlignment?, verticalArrangement? }, ...children)`
- `Row(modifier?, { horizontalAlignment?, verticalAlignment?, horizontalArrangement? }, ...children)`
- `Box(modifier?, { contentAlignment? }, ...children)`
- `LazyColumn(modifier?, { spacing? }, ...children)` with `items(array, (item, idx) => ...)`
- `Text(str, modifier?, { fontSize, fontWeight, color, maxLines, textAlign, onTap })`
- `Spacer(M.height(dp) | M.width(dp) | M.weight(1))`
- `Dots(modifier?, { data: [1,0,...], columns, dotSize?, gap?, color, empty, onTapAction? })`
- `Button(label, modifier?, { backgroundColor, textColor, cornerRadius, fontSize, paddingHorizontal, paddingVertical, onTap })`
- `Checkbox(label, stateKey, { checkedColor?, uncheckedColor?, textColor?, fontSize? })`
- `ProgressBar(progress, { max, color, backgroundColor, height })`
- `Badge(text, modifier?, { backgroundColor, textColor, cornerRadius, onTap })`
- `Image(url, modifier?, { width, height, cornerRadius, contentScale, onTap })` (supports HTTPS PNG/JPG URLs; `contentScale`: "fit" | "crop" | "fillBounds")

MODIFIERS & HELPERS:
- `Modifier` (`M`): `.fillMaxSize()`, `.fillMaxWidth()`, `.fillMaxHeight()`, `.width(dp)`, `.height(dp)`, `.size(w, h)`, `.weight(w)`, `.padding(all | { horizontal, vertical, start, end, top, bottom })`, `.background(color, RoundedCornerShape(dp))`, `.cornerRadius(dp)`, `.glass(true|false)`, `.border(widthDp, color)`, `.clickable(action(name, payload?))`
- `M3` Material You tokens: `M3.surfaceContainer`, `M3.surfaceContainerHigh`, `M3.surfaceContainerHighest`, `M3.onSurface`, `M3.onSurfaceVariant`, `M3.primary`, `M3.onPrimary`, `M3.primaryContainer`, `M3.onPrimaryContainer`, `M3.secondaryContainer`, `M3.tertiary`, `M3.tertiaryContainer`, `M3.onTertiaryContainer`
- `ColorProvider(lightHex, darkHex)` for automatic light/dark colors (supports `#RRGGBB` and translucent `#AARRGGBB`, e.g. `ColorProvider("#A8F4F8FA", "#9612171E")`).
- `FontWeight`: `Normal`, `Medium`, `SemiBold`, `Bold`
- `Arrangement.spacedBy(dp)`, `Alignment`: `Start`, `Center`, `End`, `Top`, `Bottom`, `CenterVertically`, `CenterHorizontally`, `TopStart`, etc.

DESIGN PHILOSOPHY:
- Calm, glanceable home-screen object (not a crowded dashboard).
- Quiet sentence-case label + bold hero value + 1 clear visual/interactive motif.
- Adapt cleanly to `ctx.size`: `"compact"` (1×1 / 2×1 / 1×2), `"strip"` (4×1 bar), `"small"` (2×2), `"wide"` (4×2), `"large"` (4×4).
- Now build the widget the user asks for below!
    """.trimIndent()
}
