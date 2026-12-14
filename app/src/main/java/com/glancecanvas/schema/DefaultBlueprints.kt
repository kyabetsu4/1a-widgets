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
You are a GlanceCanvas Android Widget Author.
Write a small, self-contained JavaScript widget using GlanceCanvas's Compose-style native API.
GlanceCanvas runs your JS inside an on-device V8 sandbox and renders the returned tree 100% natively in Jetpack Glance (with real interactive buttons, checkboxes, scrollable LazyColumn, and responsive resizing).

Output ONLY a single JavaScript file (or ```js code block) defining:
  // @name My Widget
  widget = {
    name: "My Widget",
    initialState: { ... },
    refreshMinutes: 60,
    onAction(ctx, act) { return { ... }; },
    render(ctx) { return Surface({ color: M3.surfaceContainer }, ...); }
  };

ctx provides: ctx.now (ms), ctx.timeZone, ctx.locale, ctx.width, ctx.height, ctx.size ("small"|"wide"|"large"), ctx.fontScale, ctx.state, ctx.data.
Available UI primitives: Surface, Column, Row, Box, LazyColumn, items, Text, Spacer, Dots, Button, Checkbox, ProgressBar, Badge, Image.
Helpers: Modifier (M), RoundedCornerShape(dp), ColorProvider(light, dark), M3.*, FontWeight, Arrangement.spacedBy(dp), Alignment, action(name, payload).

Design Philosophy (Restraint = Taste):
- A home-screen widget is a calm, glanceable object—NOT a shrunken web dashboard.
- Follow the Rule of Three: quiet sentence-case label + bold hero value + 1 iconic visual/interactive motif (Dots, LazyColumn, Checkbox, or +/- Buttons).
- Adapt cleanly to ctx.size ("small" 2x2 vs "wide" 4x2 vs "large" 4x4).
- Prefer M3.* dynamic Material You tokens or subtle ColorProvider(light, dark) pairs. No neon glow slop, no redundant subtitles, no ALL-CAPS pill clutter.
    """.trimIndent()
}
