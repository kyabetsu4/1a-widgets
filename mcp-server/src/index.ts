export interface Env {
  FIREBASE_DB_URL: string;
  FIREBASE_AUTH_TOKEN?: string;
  MCP_API_KEY?: string;
}

interface JsonRpcRequest {
  jsonrpc: "2.0";
  id?: string | number | null;
  method: string;
  params?: Record<string, unknown>;
}

const SERVER_INFO = {
  name: "1a-widgets-mcp",
  version: "1.1.0",
};

const SERVER_INSTRUCTIONS = [
  "You are connected to the user's 1a-widgets Android widget repo.",
  "ALWAYS call `list_widgets` first before creating, editing, fixing, or updating a widget so you know the exact existing widget `id` slugs on the user's phone.",
  "When updating or modifying an existing widget, call `get_widget` to read its current script if needed, and ALWAYS pass its exact existing `id` to `push_widget` so it updates in place instead of creating a duplicate.",
].join(" ");

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept, Mcp-Session-Id, MCP-Protocol-Version",
  "Access-Control-Expose-Headers": "Mcp-Session-Id",
};

const TOOLS = [
  {
    name: "push_widget",
    description:
      "Create or update a Compose-style JavaScript widget in the user's 1a-widgets Android widget repo (syncs live to their phone via Firebase Realtime Database). IMPORTANT: Always call `list_widgets` first when updating/fixing a widget and pass its exact existing `id` so it overwrites the existing widget instead of creating a duplicate.",
    inputSchema: {
      type: "object",
      properties: {
        name: {
          type: "string",
          description: "Short display name shown in the user's widget repo (e.g. 'Payday', 'Water').",
        },
        id: {
          type: "string",
          description:
            "URL-safe slug (e.g. 'payday', 'water-tracker'). REQUIRED when updating an existing widget—pass the exact `id` returned by `list_widgets`. If omitted, matches an existing widget with the same name or creates a new slug from `name`.",
        },
        script: {
          type: "string",
          description:
            "Self-contained Compose-style JavaScript defining `widget = { name, initialState, refreshMinutes, onAction(ctx, act), render(ctx) }`. Call `get_widget_api_docs` first if unsure of the API.",
        },
        refreshMinutes: {
          type: "integer",
          description: "Background refresh interval in minutes (>= 15, or 0 for tap-only). Defaults to 60.",
        },
      },
      required: ["name", "script"],
    },
  },
  {
    name: "list_widgets",
    description: "List all widgets currently stored in the user's GlanceCanvas phone widget repo.",
    inputSchema: {
      type: "object",
      properties: {},
    },
  },
  {
    name: "get_widget",
    description: "Fetch the full stored blueprint and JavaScript source for a widget by its id slug.",
    inputSchema: {
      type: "object",
      properties: {
        id: {
          type: "string",
          description: "Widget slug id (e.g. 'payday').",
        },
      },
      required: ["id"],
    },
  },
  {
    name: "delete_widget",
    description: "Delete a widget from the user's GlanceCanvas Firebase repo by its id slug.",
    inputSchema: {
      type: "object",
      properties: {
        id: {
          type: "string",
          description: "Widget slug id to delete.",
        },
      },
      required: ["id"],
    },
  },
  {
    name: "get_widget_api_docs",
    description:
      "Return the GlanceCanvas Compose-style JavaScript API reference, Material 3 tokens, and tasteful widget design rules.",
    inputSchema: {
      type: "object",
      properties: {},
    },
  },
];

const WIDGET_API_DOCS = `# GlanceCanvas Compose-Style JS Widget API

Widgets are small JavaScript modules executed on-device inside an AndroidX V8 sandbox and rendered 100% natively in Jetpack Glance.

## Design Philosophy (Restraint = Taste)
- A home-screen widget is a calm, glanceable physical object — NOT a shrunken web dashboard.
- Rule of Three: 1 quiet sentence-case label + 1 bold hero value + 1 iconic visual/interactive motif (Dots, LazyColumn, Checkbox, or +/- Buttons).
- Adapt to ctx.size ("compact" 1x1/2x1/1x2, "strip" 4x1, "small" 2x2, "wide" 4x2, "large" 4x4) and ctx.width / ctx.height.
- Corner radii: ctx.cornerRadius = native launcher widget radius (dp), ctx.innerRadius = native inner radius (dp). Root Surface defaults to ctx.cornerRadius. Concentric rule: r_inner = max(0, r_outer - padding); use concentricRadius(padding) or RoundedCornerShape(Math.max(0, ctx.cornerRadius - padding)) for nested cards.
- Prefer M3.* dynamic wallpaper tokens or subtle ColorProvider(lightHex, darkHex) pairs.
- Avoid dark SaaS neon glow slop, redundant subtitles, ALL-CAPS pill clutter, and overcrowded tables.

## Entrypoint
\`\`\`js
// @name My Widget
const M = Modifier, { Normal, SemiBold, Bold } = FontWeight;
widget = {
  name: "My Widget",
  initialState: { count: "0" },
  refreshMinutes: 60,
  onAction(ctx, act) {
    // Handles action(name, payload) taps and returns updated state keys
    if (act.name === "add") return { count: String(Number(ctx.state.count) + 1) };
    return ctx.state;
  },
  render(ctx) {
    // ctx = { now, timeZone, locale, width, height, size, fontScale, cornerRadius, innerRadius, state, data }
    return Surface({ color: M3.surfaceContainer },
      Column(M.fillMaxSize().padding(16),
        Text("Counter", { fontSize: 13, color: M3.onSurfaceVariant }),
        Text(ctx.state.count, { fontSize: 34, fontWeight: Bold, color: M3.onSurface }),
        Spacer(M.weight(1)),
        Button("+", M.fillMaxWidth(), { onTap: action("add") })
      )
    );
  }
};
\`\`\`

## Primitives & Helpers
- Containers: Surface({ color, cornerRadius?, glass?, borderColor?, borderWidth? }, ...), Column(mod?, opts?, ...), Row(mod?, opts?, ...), Box(mod?, opts?, ...), LazyColumn(mod?, { spacing? }, items(arr, fn))
- Elements: Text(str, mod?, { fontSize, fontWeight, color, maxLines, textAlign, onTap }), Spacer(mod), Dots(mod?, { data, columns, dotSize?, gap?, color, empty, onTapAction? }), Button(label, mod?, { backgroundColor, textColor, cornerRadius, fontSize, paddingHorizontal, paddingVertical, onTap }), Checkbox(label, stateKey, opts?), ProgressBar(progress, opts?), Badge(text, mod?, opts?), Image(url, mod?, opts?)
- Modifiers (M): .fillMaxSize(), .fillMaxWidth(), .fillMaxHeight(), .width(dp), .height(dp), .size(w, h), .weight(w), .padding(all | { start, end, top, bottom, horizontal, vertical }), .background(color, RoundedCornerShape(dp)), .cornerRadius(dp), .glass(true|false), .border(widthDp, color), .clickable(action(...))
- Colors: M3.surfaceContainer, M3.surfaceContainerHigh, M3.surfaceContainerHighest, M3.onSurface, M3.onSurfaceVariant, M3.primary, M3.onPrimary, M3.primaryContainer, M3.onPrimaryContainer, M3.secondaryContainer, M3.tertiary, M3.tertiaryContainer, M3.onTertiaryContainer, or ColorProvider("#light", "#dark") — supports both opaque #RRGGBB and translucent #AARRGGBB (e.g. ColorProvider("#A8F4F8FA", "#9612171E") auto-renders frosted glass with sheen + 1dp rim unless glass: false)
- Helpers: FontWeight (Normal, Medium, SemiBold, Bold), Arrangement.spacedBy(dp), Alignment, action(name, payload?)`;

function slugify(input: string): string {
  const slug = input
    .trim()
    .toLowerCase()
    .replace(/[ _]+/g, "-")
    .replace(/[^a-z0-9-]+/g, "")
    .replace(/-+/g, "-")
    .replace(/^-|-$/g, "");
  return slug || "widget";
}

function stripFences(input: string): string {
  const trimmed = input.trim();
  if (trimmed.startsWith("```")) {
    const firstNl = trimmed.indexOf("\n");
    const lastFence = trimmed.lastIndexOf("```");
    if (firstNl !== -1 && lastFence > firstNl) {
      return trimmed.slice(firstNl + 1, lastFence).trim();
    }
  }
  return trimmed;
}

function firebaseUrl(env: Env, path: string): string {
  const base = (env.FIREBASE_DB_URL || "").trim().replace(/\/+$/, "");
  if (!base || base.includes("<your-project>")) {
    throw new Error("FIREBASE_DB_URL is not configured in wrangler.toml or Worker secrets.");
  }
  const cleanPath = path.replace(/^\/+/, "");
  const url = `${base}/${cleanPath}.json`;
  if (env.FIREBASE_AUTH_TOKEN && env.FIREBASE_AUTH_TOKEN.trim().length > 0) {
    return `${url}?auth=${encodeURIComponent(env.FIREBASE_AUTH_TOKEN.trim())}`;
  }
  return url;
}

function isAuthorized(request: Request, env: Env): boolean {
  const expected = env.MCP_API_KEY?.trim();
  if (!expected) return true;
  const auth = request.headers.get("Authorization") || "";
  if (auth === `Bearer ${expected}`) return true;
  const url = new URL(request.url);
  return url.searchParams.get("key") === expected;
}

function jsonResponse(body: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function toolResult(text: string, isError = false) {
  return {
    content: [{ type: "text", text }],
    ...(isError ? { isError: true } : {}),
  };
}

async function handleToolCall(
  name: string,
  args: Record<string, unknown>,
  env: Env
): Promise<ReturnType<typeof toolResult>> {
  switch (name) {
    case "get_widget_api_docs":
      return toolResult(WIDGET_API_DOCS);

    case "list_widgets": {
      const res = await fetch(firebaseUrl(env, "glancecanvas/widgets"));
      if (!res.ok) {
        return toolResult(`Firebase error (${res.status}): ${await res.text()}`, true);
      }
      const data = (await res.json()) as Record<string, Record<string, unknown>> | null;
      if (!data || Object.keys(data).length === 0) {
        return toolResult("No widgets in Firebase repo yet.");
      }
      const summary = Object.entries(data).map(([id, w]) => ({
        id,
        name: typeof w?.name === "string" ? w.name : id,
        refreshIntervalMinutes: w?.refreshIntervalMinutes ?? 60,
        engine: w?.script ? "js" : w?.root ? "native-json" : "html",
      }));
      return toolResult(JSON.stringify(summary, null, 2));
    }

    case "get_widget": {
      const id = slugify(String(args.id || ""));
      const res = await fetch(firebaseUrl(env, `glancecanvas/widgets/${id}`));
      if (!res.ok) {
        return toolResult(`Firebase error (${res.status}): ${await res.text()}`, true);
      }
      const data = await res.json();
      if (!data) {
        return toolResult(`Widget '${id}' not found.`, true);
      }
      return toolResult(JSON.stringify(data, null, 2));
    }

    case "push_widget": {
      const widgetName = String(args.name || "").trim();
      const script = stripFences(String(args.script || ""));
      if (!widgetName) return toolResult("'name' is required.", true);
      if (!script.includes("widget") || !script.includes("render")) {
        return toolResult(
          "'script' must define `widget = { render(ctx) { ... } }`.",
          true
        );
      }

      // Inspect existing widgets so we can update in place when matching by id or name
      let existingWidgets: Record<string, Record<string, unknown>> = {};
      try {
        const listRes = await fetch(firebaseUrl(env, "glancecanvas/widgets"));
        if (listRes.ok) {
          const parsed = (await listRes.json()) as Record<string, Record<string, unknown>> | null;
          if (parsed && typeof parsed === "object") existingWidgets = parsed;
        }
      } catch {
        // Proceed even if pre-check fails
      }

      const rawExplicitId = typeof args.id === "string" ? args.id.trim() : "";
      const nameSlug = slugify(widgetName);
      let id: string;
      let matchedExisting = false;

      if (rawExplicitId) {
        id = slugify(rawExplicitId);
        matchedExisting = Boolean(existingWidgets[id]);
      } else if (existingWidgets[nameSlug]) {
        id = nameSlug;
        matchedExisting = true;
      } else {
        const lowerName = widgetName.toLowerCase();
        const foundByName = Object.entries(existingWidgets).find(([, w]) => {
          const existingName = typeof w?.name === "string" ? w.name.trim() : "";
          return (
            existingName.toLowerCase() === lowerName ||
            (existingName.length > 0 && slugify(existingName) === nameSlug)
          );
        });
        if (foundByName) {
          id = foundByName[0];
          matchedExisting = true;
        } else {
          id = nameSlug;
        }
      }

      const refreshMinutes =
        typeof args.refreshMinutes === "number" && Number.isFinite(args.refreshMinutes)
          ? Math.max(0, Math.round(args.refreshMinutes))
          : 60;

      const blueprint = {
        id,
        name: widgetName,
        refreshIntervalMinutes: refreshMinutes,
        widthDp: 160,
        heightDp: 160,
        script,
      };

      const res = await fetch(firebaseUrl(env, `glancecanvas/widgets/${id}`), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(blueprint),
      });

      if (!res.ok) {
        return toolResult(`Failed to push to Firebase (${res.status}): ${await res.text()}`, true);
      }

      const allIds = Array.from(new Set([...Object.keys(existingWidgets), id])).sort();
      const verb = matchedExisting ? "Updated existing" : "Created new";
      const hint =
        !matchedExisting && Object.keys(existingWidgets).length > 0
          ? ` If you meant to update an existing widget instead, call push_widget with its exact id and delete_widget("${id}").`
          : "";

      return toolResult(
        `${verb} widget "${widgetName}" (id: "${id}"). Repo widgets: [${allIds.join(", ")}].${hint}`
      );
    }

    case "delete_widget": {
      const id = slugify(String(args.id || ""));
      const res = await fetch(firebaseUrl(env, `glancecanvas/widgets/${id}`), {
        method: "DELETE",
      });
      if (!res.ok) {
        return toolResult(`Failed to delete from Firebase (${res.status}): ${await res.text()}`, true);
      }
      return toolResult(`Deleted widget "${id}" from GlanceCanvas Firebase repo.`);
    }

    default:
      return toolResult(`Unknown tool: ${name}`, true);
  }
}

async function handleJsonRpcMessage(
  req: JsonRpcRequest,
  env: Env
): Promise<{ response?: unknown; sessionId?: string }> {
  const id = req.id ?? null;

  if (req.method === "notifications/initialized" || req.method === "notifications/cancelled") {
    return {};
  }

  if (req.method === "initialize") {
    const requestedVersion =
      typeof req.params?.protocolVersion === "string"
        ? req.params.protocolVersion
        : "2025-03-26";
    return {
      sessionId: crypto.randomUUID(),
      response: {
        jsonrpc: "2.0",
        id,
        result: {
          protocolVersion: requestedVersion,
          capabilities: { tools: { listChanged: false } },
          serverInfo: SERVER_INFO,
          instructions: SERVER_INSTRUCTIONS,
        },
      },
    };
  }

  if (req.method === "ping") {
    return { response: { jsonrpc: "2.0", id, result: {} } };
  }

  if (req.method === "tools/list") {
    return { response: { jsonrpc: "2.0", id, result: { tools: TOOLS } } };
  }

  if (req.method === "resources/list") {
    return { response: { jsonrpc: "2.0", id, result: { resources: [] } } };
  }

  if (req.method === "prompts/list") {
    return { response: { jsonrpc: "2.0", id, result: { prompts: [] } } };
  }

  if (req.method === "tools/call") {
    const toolName = String(req.params?.name || "");
    const toolArgs = (req.params?.arguments as Record<string, unknown>) || {};
    try {
      const result = await handleToolCall(toolName, toolArgs, env);
      return { response: { jsonrpc: "2.0", id, result } };
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      return {
        response: {
          jsonrpc: "2.0",
          id,
          result: toolResult(`Internal error: ${msg}`, true),
        },
      };
    }
  }

  return {
    response: {
      jsonrpc: "2.0",
      id,
      error: { code: -32601, message: `Method not found: ${req.method}` },
    },
  };
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse({
        ok: true,
        service: SERVER_INFO.name,
        version: SERVER_INFO.version,
        mcpEndpoint: "/mcp",
      });
    }

    const isMcpPath = url.pathname === "/mcp" || url.pathname === "/";
    if (!isMcpPath) {
      return jsonResponse({ error: "Not found" }, 404);
    }

    if (!isAuthorized(request, env)) {
      return jsonResponse({ error: "Unauthorized" }, 401);
    }

    // Handle Streamable HTTP / SSE GET probe cleanly
    if (request.method === "GET") {
      const accept = request.headers.get("Accept") || "";
      if (accept.includes("text/event-stream")) {
        const encoder = new TextEncoder();
        const stream = new ReadableStream({
          start(controller) {
            controller.enqueue(encoder.encode(": connected\n\n"));
          },
        });
        return new Response(stream, {
          status: 200,
          headers: {
            "Content-Type": "text/event-stream",
            "Cache-Control": "no-cache",
            Connection: "keep-alive",
            ...CORS_HEADERS,
          },
        });
      }
      return jsonResponse({
        ok: true,
        service: SERVER_INFO.name,
        version: SERVER_INFO.version,
        mcpEndpoint: "/mcp",
      });
    }

    // Session teardown
    if (request.method === "DELETE") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method !== "POST") {
      return new Response("Method Not Allowed", {
        status: 405,
        headers: { Allow: "GET, POST, DELETE, OPTIONS", ...CORS_HEADERS },
      });
    }

    let payload: unknown;
    try {
      payload = await request.json();
    } catch {
      return jsonResponse(
        { jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } },
        400
      );
    }

    const incomingSessionId = request.headers.get("Mcp-Session-Id") || undefined;

    if (Array.isArray(payload)) {
      const results: unknown[] = [];
      let sessionId = incomingSessionId;
      for (const item of payload) {
        const handled = await handleJsonRpcMessage(item as JsonRpcRequest, env);
        if (handled.sessionId) sessionId = handled.sessionId;
        if (handled.response !== undefined) results.push(handled.response);
      }
      if (results.length === 0) {
        return new Response(null, { status: 202, headers: CORS_HEADERS });
      }
      const extra: Record<string, string> = sessionId ? { "Mcp-Session-Id": sessionId } : {};
      return jsonResponse(results, 200, extra);
    }

    const handled = await handleJsonRpcMessage(payload as JsonRpcRequest, env);
    if (handled.response === undefined) {
      return new Response(null, { status: 202, headers: CORS_HEADERS });
    }
    const sessionId = handled.sessionId || incomingSessionId;
    const extra: Record<string, string> = sessionId ? { "Mcp-Session-Id": sessionId } : {};
    return jsonResponse(handled.response, 200, extra);
  },
};
