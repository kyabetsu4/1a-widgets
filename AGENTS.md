# 1a-widgets — Agent & Runtime Reference

1a-widgets is an Android **JS → 100% Native Interactive Jetpack Glance** widget repo & runtime built with **Kotlin (JVM 17)**, **AndroidX JavaScriptEngine (V8)**, **Jetpack Glance 1.1.1**, **WorkManager**, **Coil**, **DataStore**, and **Firebase Realtime Database + FCM**.

---

## Core Package Layout (`com.glancecanvas`)
- `engine/JsRuntimePrelude.kt` — Compose-style JavaScript UI DSL (`Surface`, `Column`, `Row`, `Box`, `LazyColumn`, `items`, `Text`, `Spacer`, `Dots`, `Button`, `Checkbox`, `ProgressBar`, `Badge`, `Image`, `Modifier`, `RoundedCornerShape`, `ColorProvider(light, dark)`, `M3.*`, `FontWeight`, `Arrangement`, `Alignment`, `action(name, payload)`).
- `engine/JsWidgetEngine.kt` — Sandboxed AndroidX V8 isolate runner that executes `widget.render(ctx)` (with live `ctx.width`, `ctx.height`, `ctx.size`, `ctx.now`, `ctx.timeZone`, `ctx.locale`, `ctx.cornerRadius` / `ctx.innerRadius` (native launcher widget radii in dp; `engine/WidgetRadii.kt`), `ctx.state`, `ctx.data`) and `widget.onAction(ctx, act)` off the main thread.
- `schema/WidgetBlueprint.kt` — Strict `kotlinx.serialization` schema supporting JS widgets (`script`), native `UiNode` trees (`column`, `row`, `box`, `lazy_column`, `text`, `spacer`, `button`, `checkbox`, `dot_grid`, `progress_bar`, `badge`, `Image`), and `TapAction`s (`js_action`, `increment`, `decrement`, `toggle`, `cycle`, `set_state`, `refresh_widget`, `http_post`, `open_url`). `BlueprintParser` accepts raw `.js` files directly!
- `schema/DefaultBlueprints.kt` — Starter Compose-style JS widgets (`payday` responsive dot-matrix + upcoming `LazyColumn`, `water-tracker` interactive counter with tappable dots & `−`/`+` buttons) and `GeminiSystemPrompt`.
- `engine/GlanceInterpreter.kt` — Native Jetpack Glance renderer (root container gets `appWidgetBackground()` and defaults to `system_app_widget_background_radius`; concentric rule `r_inner = max(0, r_outer - padding)`, JS helper `concentricRadius(padding)`; glass rims are `widget_glass_rim_<r>` vector shapes with the stroke inset by half its width) with Material You tokens + `light|dark` `ColorProvider` pairs, native scrollable `LazyColumn`, interactive `Button`/`Checkbox`/`Dots`, and `errorContainer` fallback.
- `engine/TapActionExecutor.kt` — Shared action executor running `JsWidgetEngine.runAction` and declarative state mutations for both home-screen Glance taps and in-app previews.
- `widget/WidgetTapReceiver.kt` + `widget/DirectWidgetPush.kt` — Home-screen tap fast path: taps arrive on a `goAsync()` receiver tagged with the concrete `appWidgetId`, run in the warm V8 isolate, then the shared `DynamicCanvasContent` tree (`widget/WidgetRenderModel.kt`) is composed in-process with `GlanceRemoteViews` and pushed via `AppWidgetManager.updateAppWidget`, skipping Glance's `SessionWorker` (WorkManager). `GlanceAppWidget.update` / `provideGlance` stay in charge of resize, boot and sync updates. Tap timings log under `GlanceCanvasPerf` (`adb logcat -s GlanceCanvasPerf`).
- `ui/WidgetPreview.kt` — Live **interactive** Compose preview with `2×2` | `4×2` | `4×4` responsive size switcher for JS widgets.
- `ui/MainActivity.kt` & `ui/WidgetConfigActivity.kt` — Minimal Widget Repo gallery (swipe-to-delete, `✕` quick-delete, Import `.js`/`.json` file, Share Target) and visual Home-Screen Widget Picker.
- `widget/SlotWidgets.kt`, `worker/WidgetSyncWorker.kt`, `sync/FirebaseBlueprintSync.kt`, `sync/WidgetPushMessagingService.kt` — Single unlimited widget receiver, periodic sync worker, and Firebase `/glancecanvas/widgets/<id>` + FCM wake-up.

## Build & Verify
```bash
./gradlew testDebugUnitTest assembleDebug
```
