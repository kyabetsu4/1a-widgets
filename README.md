# GlanceCanvas

**An open-source Android widget repo & runtime that executes Compose-style JavaScript widgets inside an on-device V8 sandbox and renders them 100% natively with Jetpack Glance & Material 3 Expressive.**

Write (or ask Gemini/Claude to write) a tiny self-contained `.js` file using a Compose-style API (`Surface`, `Column`, `Row`, `Box`, `LazyColumn`, `Text`, `Dots`, `Button`, `Checkbox`), push it straight to your phone via the included **Cloudflare Workers MCP server** (or import/share the `.js` file), and place **unlimited interactive widgets** on your Android home screen — no recurring LLM calls required.

---

## Highlights
- **JS → 100% Native Jetpack Glance:** Powered by AndroidX `JavaScriptEngine` (sandboxed V8 with full ES2023 + `Intl.DateTimeFormat`). Real local date/math logic, real scrollable `LazyColumn`s, real clickable `Button`/`Checkbox`/`Dots` with persistent per-widget state (`onAction(ctx, act)`).
- **Responsive Resizing:** `render(ctx)` receives live `ctx.width`, `ctx.height`, and `ctx.size` (`"small"` | `"wide"` | `"large"`), adapting cleanly when you resize a widget from `2×2` to `4×2` or `4×4`.
- **Material 3 Expressive + Google Sans:** Dynamic wallpaper-extracted Material You tokens (`M3.*`) plus `ColorProvider(lightHex, darkHex)` pairs, live interactive previews (`2×2` / `4×2` / `4×4`) right inside the app, and a visual Home-Screen Widget Picker.
- **Unlimited Widget Repo:** Single Android widget provider (`GlanceCanvasWidgetReceiver`) — place as many home-screen widgets as you want and bind each one to any widget in your repo.
- **Zero-Friction AI Piping:** Includes a ready-to-deploy **Streamable HTTP MCP server** (`mcp-server/`) for Cloudflare Workers + an upload-ready **AI Skill** (`skills/glancecanvas-widget-author/SKILL.md`).

---

## 1. Quick Start (Build & Run Locally — Zero Cloud Setup)

### Requirements
- Android Studio or JDK 17 + Android SDK (`compileSdk 35`, `minSdk 26`)
- Android 8.0+ device (Android 12+ recommended for dynamic Material You wallpaper colors)

### Build the APK
```bash
git clone https://github.com/kyabetsu4/glancecanvas.git
cd glancecanvas
./gradlew testDebugUnitTest assembleDebug
```
Install `app/build/outputs/apk/debug/app-debug.apk` on your phone:
```bash
adb install app/build/outputs/apk/debug/app-debug.apk
```
> **Note:** GitHub Actions (`.github/workflows/build-apk.yml`) automatically runs unit tests and publishes a downloadable `glancecanvas-debug-apk` artifact on every push to `main`.

### Place Widgets on Your Home Screen
1. Long-press your home screen → **Widgets** → **GlanceCanvas**.
2. Drag a widget onto your home screen and pick any widget from your repo (includes starter **Payday** and **Water** interactive JS widgets).
3. Add more widgets anytime by tapping **`New widget`** → **Import** (`.js` / `.json`) or **Paste**, or by using Android's **Share Sheet** from Gemini/Claude.

---

## 2. Optional: Cloud Sync via Firebase Realtime Database + FCM

Enable live cloud sync (and remote AI pushes via MCP):

1. Create a free project in the [Firebase Console](https://console.firebase.google.com).
2. Go to **Build → Realtime Database → Create Database** and copy your DB URL (`https://<your-project>-default-rtdb.firebaseio.com`).
3. Open **GlanceCanvas** on your phone → tap **Settings** (gear icon) → paste your **Firebase Realtime DB URL** (and optional auth token if your rules require auth) → tap **Save & sync**.

### Optional: Background FCM Silent Wake-Ups
Without `google-services.json`, the app compiles cleanly and syncs live while open + via WorkManager in the background. To enable instant silent wake-ups when the app is closed:
1. In Firebase Console → **Project Settings → Add app → Android** with package name **`com.glancecanvas`**.
2. Download `google-services.json` and place it at `app/google-services.json` *(gitignored)*.
3. Rebuild the APK (`./gradlew assembleDebug`). Gradle detects `app/google-services.json` automatically and enables the Google Services plugin.
   - For GitHub Actions builds with FCM, store the base64-encoded file in a repo secret named `GOOGLE_SERVICES_JSON`.

---

## 3. Optional: Deploy the Remote MCP Server (Cloudflare Workers)

Pipe widgets directly from **Gemini**, **Claude**, **Cursor**, or **Antigravity** to your phone over HTTPS:

1. Edit `mcp-server/wrangler.toml` and set your Firebase Realtime Database URL:
   ```toml
   [vars]
   FIREBASE_DB_URL = "https://<your-project>-default-rtdb.firebaseio.com"
   ```
2. Deploy to Cloudflare Workers (free tier):
   ```bash
   cd mcp-server
   npm install
   npx wrangler login
   npx wrangler deploy
   ```
3. *(Recommended)* Protect your endpoint with an API key:
   ```bash
   npx wrangler secret put MCP_API_KEY
   ```
4. Connect your deployed URL in your AI client's MCP settings:
   ```
   https://glancecanvas-mcp.<your-subdomain>.workers.dev/mcp
   ```
   Exposed tools: `push_widget`, `list_widgets`, `get_widget`, `delete_widget`, `get_widget_api_docs`.

---

## 4. Upload the AI Skill
Upload [`skills/glancecanvas-widget-author/SKILL.md`](skills/glancecanvas-widget-author/SKILL.md) to Gemini or Claude so your assistant knows the exact Compose-style JS API, Material 3 tokens, and tasteful widget design guidelines.

---

## Architecture Overview
- `app/src/main/java/com/glancecanvas/engine/JsRuntimePrelude.kt` — Compose-style JS UI DSL
- `app/src/main/java/com/glancecanvas/engine/JsWidgetEngine.kt` — Sandboxed AndroidX V8 isolate runner
- `app/src/main/java/com/glancecanvas/engine/GlanceInterpreter.kt` — Native Jetpack Glance renderer
- `app/src/main/java/com/glancecanvas/engine/TapActionExecutor.kt` — Interactive state & action runner
- `app/src/main/java/com/glancecanvas/ui/` — Material 3 Expressive + Google Sans app, live interactive previews, and Home-Screen Picker
- `mcp-server/` — Cloudflare Workers Streamable HTTP MCP server
- `skills/glancecanvas-widget-author/SKILL.md` — Ready-to-upload AI widget-authoring Skill

## License
MIT — see [LICENSE](LICENSE).
