# GlanceCanvas Remote MCP Server (Cloudflare Workers)

A lightweight Streamable HTTP MCP server (`POST /mcp`) that lets any remote-MCP-capable AI client (Gemini CLI, Antigravity, Claude, Cursor, etc.) push, list, edit, and delete Compose-style JavaScript widgets straight to your Android phone via Firebase Realtime Database.

## Tools Exposed
- `push_widget(name, script, id?, refreshMinutes?)` — Validates & pushes a JS widget to `/glancecanvas/widgets/<id>.json`.
- `list_widgets()` — Lists all widgets in your GlanceCanvas repo.
- `get_widget(id)` — Reads a widget's full blueprint & JS source.
- `delete_widget(id)` — Removes a widget from your repo.
- `get_widget_api_docs()` — Returns the Compose-style JS API & widget design rules.

## Deploy to Cloudflare Workers (Free Tier)
```bash
cd mcp-server
npm install
npx wrangler login
npx wrangler deploy
```

Cloudflare will print your live URL, e.g.:
`https://glancecanvas-mcp.<your-subdomain>.workers.dev/mcp`

### Optional: Lock Down With an API Key
```bash
npx wrangler secret put MCP_API_KEY
```
When `MCP_API_KEY` is set, clients authenticate with `Authorization: Bearer <key>` (or `?key=<key>`).
