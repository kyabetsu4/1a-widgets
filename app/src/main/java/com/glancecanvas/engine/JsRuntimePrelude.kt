package com.glancecanvas.engine

/**
 * Pure JavaScript Compose-style UI DSL injected before every GlanceCanvas JS widget.
 * Compatible with Claude-style widget scripts (Modifier, ColorProvider, Column, Row, Box,
 * Surface, LazyColumn, Text, Dots, Arrangement, Alignment, FontWeight, items) plus interactive
 * GlanceCanvas controls (Button, Checkbox, ProgressBar, Badge, Image, M3 tokens, action()).
 */
object JsRuntimePrelude {

    val CODE: String = """
        // Native launcher radii (dp), refreshed from ctx before every render.
        const __radii = { outer: 24, inner: 16 };
        function __glcSetCtx(ctx) {
          if (ctx && typeof ctx.cornerRadius === "number") __radii.outer = ctx.cornerRadius;
          if (ctx && typeof ctx.innerRadius === "number") __radii.inner = ctx.innerRadius;
        }
        // Concentric corner rule: r_inner = max(0, r_outer - padding). outerDp defaults to ctx.cornerRadius.
        function concentricRadius(paddingDp, outerDp) {
          const outer = outerDp !== undefined ? Number(outerDp) : __radii.outer;
          return Math.max(0, Math.round(outer - (Number(paddingDp) || 0)));
        }

        const __MOD_TAG = "__mod__";
        function __isMod(v) { return v && typeof v === "object" && v.__tag === __MOD_TAG; }
        function __isNode(v) { return v && typeof v === "object" && typeof v.type === "string" && !v.__tag; }
        function __isOpts(v) { return v && typeof v === "object" && !Array.isArray(v) && !__isMod(v) && !__isNode(v); }

        function __makeMod(props) {
          const base = Object.assign({ __tag: __MOD_TAG }, props);
          return {
            __tag: __MOD_TAG,
            __props: base,
            fillMaxSize() { return __makeMod(Object.assign({}, base, { fillMaxWidth: true, fillMaxHeight: true })); },
            fillMaxWidth() { return __makeMod(Object.assign({}, base, { fillMaxWidth: true })); },
            fillMaxHeight() { return __makeMod(Object.assign({}, base, { fillMaxHeight: true })); },
            fillParentMaxHeight(f) { return __makeMod(Object.assign({}, base, { fillMaxHeight: true })); },
            width(dp) { return __makeMod(Object.assign({}, base, { width: Math.round(dp) })); },
            height(dp) { return __makeMod(Object.assign({}, base, { height: Math.round(dp) })); },
            size(w, h) { return __makeMod(Object.assign({}, base, { width: Math.round(w), height: Math.round(h === undefined ? w : h) })); },
            weight(w) { return __makeMod(Object.assign({}, base, { weight: Number(w) })); },
            padding(p) {
              if (typeof p === "number") {
                return __makeMod(Object.assign({}, base, { padding: Math.round(p) }));
              }
              if (p && typeof p === "object") {
                const next = Object.assign({}, base);
                if (p.horizontal !== undefined) { next.paddingStart = Math.round(p.horizontal); next.paddingEnd = Math.round(p.horizontal); }
                if (p.vertical !== undefined) { next.paddingTop = Math.round(p.vertical); next.paddingBottom = Math.round(p.vertical); }
                if (p.start !== undefined) next.paddingStart = Math.round(p.start);
                if (p.end !== undefined) next.paddingEnd = Math.round(p.end);
                if (p.top !== undefined) next.paddingTop = Math.round(p.top);
                if (p.bottom !== undefined) next.paddingBottom = Math.round(p.bottom);
                return __makeMod(next);
              }
              return __makeMod(base);
            },
            background(color, shape) {
              const next = Object.assign({}, base, { backgroundColor: __color(color) });
              if (shape && shape.cornerRadius !== undefined) next.cornerRadius = Math.round(shape.cornerRadius);
              return __makeMod(next);
            },
            cornerRadius(dp) { return __makeMod(Object.assign({}, base, { cornerRadius: Math.round(dp) })); },
            glass(enabled) { return __makeMod(Object.assign({}, base, { glass: enabled === undefined ? true : Boolean(enabled) })); },
            border(widthOrColor, maybeColor) {
              const next = Object.assign({}, base);
              if (typeof widthOrColor === "number") {
                next.borderWidth = Number(widthOrColor);
                if (maybeColor !== undefined) next.borderColor = __color(maybeColor);
              } else if (widthOrColor !== undefined) {
                next.borderWidth = 1;
                next.borderColor = __color(widthOrColor);
              }
              return __makeMod(next);
            },
            clip(shape) {
              if (shape && shape.cornerRadius !== undefined) {
                return __makeMod(Object.assign({}, base, { cornerRadius: Math.round(shape.cornerRadius) }));
              }
              return __makeMod(base);
            },
            clickable(act) { return __makeMod(Object.assign({}, base, { onTap: __normalizeAction(act) })); },
            semantics() { return __makeMod(base); }
          };
        }

        const Modifier = __makeMod({});
        function RoundedCornerShape(dp) { return { cornerRadius: dp }; }
        function ColorProvider(light, dark) { return dark ? (light + "|" + dark) : light; }
        function __color(c) {
          if (c === null || c === undefined) return null;
          if (typeof c === "string") return c;
          if (c.light) return c.dark ? (c.light + "|" + c.dark) : c.light;
          return String(c);
        }

        const M3 = {
          primary: "primary",
          onPrimary: "onPrimary",
          primaryContainer: "primaryContainer",
          onPrimaryContainer: "onPrimaryContainer",
          secondary: "secondary",
          onSecondary: "onSecondary",
          secondaryContainer: "secondaryContainer",
          onSecondaryContainer: "onSecondaryContainer",
          tertiary: "tertiary",
          onTertiary: "onTertiary",
          tertiaryContainer: "tertiaryContainer",
          onTertiaryContainer: "onTertiaryContainer",
          surface: "surface",
          surfaceContainerLow: "surfaceContainerLow",
          surfaceContainer: "surfaceContainer",
          surfaceContainerHigh: "surfaceContainerHigh",
          surfaceContainerHighest: "surfaceContainerHighest",
          onSurface: "onSurface",
          onSurfaceVariant: "onSurfaceVariant",
          outline: "outline",
          errorContainer: "errorContainer",
          onErrorContainer: "onErrorContainer"
        };

        const FontWeight = { Normal: "normal", Medium: "medium", SemiBold: "bold", Bold: "bold" };
        const TextOverflow = { Ellipsis: "ellipsis", Clip: "clip" };
        const ContentScale = { Fit: "fit", Crop: "crop", FillBounds: "fillBounds" };
        const Arrangement = {
          Start: "start", Center: "center", End: "end",
          Top: "top", Bottom: "bottom",
          spacedBy(dp) { return { spacedBy: Math.round(dp) }; }
        };
        const Alignment = {
          Start: "start", CenterHorizontally: "center", End: "end",
          Top: "top", CenterVertically: "center", Bottom: "bottom",
          Center: "center", TopStart: "topStart", TopCenter: "topCenter", TopEnd: "topEnd",
          CenterStart: "centerStart", CenterEnd: "centerEnd",
          BottomStart: "bottomStart", BottomCenter: "bottomCenter", BottomEnd: "bottomEnd"
        };

        function action(name, payload) {
          return { type: "js_action", name: String(name), payload: payload === undefined ? "" : String(payload) };
        }
        function __normalizeAction(act) {
          if (!act) return null;
          if (typeof act === "string") return action(act, "");
          if (act.type) return act;
          if (act.name) return action(act.name, act.payload);
          return null;
        }

        function __flattenChildren(args) {
          const out = [];
          for (const a of args) {
            if (a === null || a === undefined || a === false) continue;
            if (Array.isArray(a)) {
              for (const sub of __flattenChildren(a)) out.push(sub);
            } else if (__isNode(a)) {
              out.push(a);
            }
          }
          return out;
        }

        function __insertSpacers(children, gap, isRow) {
          if (!gap || gap <= 0 || children.length <= 1) return children;
          const out = [];
          for (let i = 0; i < children.length; i++) {
            if (i > 0) out.push(isRow ? { type: "spacer", width: gap } : { type: "spacer", height: gap });
            out.push(children[i]);
          }
          return out;
        }

        function __parseContainerArgs(args) {
          let mod = {}, opts = {}, start = 0;
          if (start < args.length && __isMod(args[start])) { mod = args[start].__props; start++; }
          if (start < args.length && __isOpts(args[start])) { opts = args[start]; start++; }
          const children = __flattenChildren(args.slice(start));
          return { mod, opts, children };
        }

        function __applyBoxMod(node, mod) {
          if (mod.padding !== undefined) node.padding = mod.padding;
          if (mod.paddingStart !== undefined) node.paddingStart = mod.paddingStart;
          if (mod.paddingEnd !== undefined) node.paddingEnd = mod.paddingEnd;
          if (mod.paddingTop !== undefined) node.paddingTop = mod.paddingTop;
          if (mod.paddingBottom !== undefined) node.paddingBottom = mod.paddingBottom;
          if (mod.backgroundColor !== undefined) node.backgroundColor = mod.backgroundColor;
          if (mod.cornerRadius !== undefined) node.cornerRadius = mod.cornerRadius;
          if (mod.glass !== undefined) node.glass = mod.glass;
          if (mod.borderColor !== undefined) node.borderColor = mod.borderColor;
          if (mod.borderWidth !== undefined) node.borderWidth = mod.borderWidth;
          if (mod.width !== undefined) node.width = mod.width;
          if (mod.height !== undefined) node.height = mod.height;
          if (mod.weight !== undefined) node.weight = mod.weight;
          if (mod.fillMaxWidth) node.fillMaxWidth = true;
          if (mod.fillMaxHeight) node.fillMaxHeight = true;
          if (mod.onTap) node.onTap = mod.onTap;
          return node;
        }

        function Column(...args) {
          const { mod, opts, children } = __parseContainerArgs(args);
          const gap = (opts.verticalArrangement && opts.verticalArrangement.spacedBy) || 0;
          const vAlign = typeof opts.verticalArrangement === "string" ? opts.verticalArrangement : opts.verticalAlignment;
          const node = __applyBoxMod({
            type: "column",
            horizontalAlignment: opts.horizontalAlignment || null,
            verticalAlignment: vAlign || null,
            children: __insertSpacers(children, gap, false)
          }, mod);
          if (opts.glass !== undefined) node.glass = Boolean(opts.glass);
          if (opts.borderColor !== undefined) node.borderColor = __color(opts.borderColor);
          if (opts.borderWidth !== undefined) node.borderWidth = Number(opts.borderWidth);
          return node;
        }

        function Row(...args) {
          const { mod, opts, children } = __parseContainerArgs(args);
          const gap = (opts.horizontalArrangement && opts.horizontalArrangement.spacedBy) || 0;
          const hAlign = typeof opts.horizontalArrangement === "string" ? opts.horizontalArrangement : opts.horizontalAlignment;
          const node = __applyBoxMod({
            type: "row",
            horizontalAlignment: hAlign || null,
            verticalAlignment: opts.verticalAlignment || null,
            children: __insertSpacers(children, gap, true)
          }, mod);
          if (opts.glass !== undefined) node.glass = Boolean(opts.glass);
          if (opts.borderColor !== undefined) node.borderColor = __color(opts.borderColor);
          if (opts.borderWidth !== undefined) node.borderWidth = Number(opts.borderWidth);
          return node;
        }

        function Box(...args) {
          const { mod, opts, children } = __parseContainerArgs(args);
          const node = __applyBoxMod({
            type: "box",
            contentAlignment: opts.contentAlignment || "center",
            children
          }, mod);
          if (opts.glass !== undefined) node.glass = Boolean(opts.glass);
          if (opts.borderColor !== undefined) node.borderColor = __color(opts.borderColor);
          if (opts.borderWidth !== undefined) node.borderWidth = Number(opts.borderWidth);
          return node;
        }

        function Surface(...args) {
          const { mod, opts, children } = __parseContainerArgs(args);
          const bg = __color(opts.color) || mod.backgroundColor || "surfaceContainer";
          const radius = opts.cornerRadius !== undefined ? Math.round(opts.cornerRadius) : (mod.cornerRadius !== undefined ? mod.cornerRadius : __radii.outer);
          const node = __applyBoxMod({
            type: "box",
            backgroundColor: bg,
            cornerRadius: radius,
            contentAlignment: "topStart",
            fillMaxWidth: true,
            fillMaxHeight: true,
            children
          }, mod);
          if (opts.glass !== undefined) node.glass = Boolean(opts.glass);
          if (opts.borderColor !== undefined) node.borderColor = __color(opts.borderColor);
          if (opts.borderWidth !== undefined) node.borderWidth = Number(opts.borderWidth);
          return node;
        }

        function LazyColumn(...args) {
          const { mod, opts, children } = __parseContainerArgs(args);
          const spacing = (opts.verticalArrangement && opts.verticalArrangement.spacedBy) || opts.spacing || 8;
          const node = {
            type: "lazy_column",
            spacing,
            fillMaxWidth: true,
            fillMaxHeight: true,
            children
          };
          if (mod.padding !== undefined) node.padding = mod.padding;
          if (mod.backgroundColor !== undefined) node.backgroundColor = mod.backgroundColor;
          if (mod.cornerRadius !== undefined) node.cornerRadius = mod.cornerRadius;
          if (mod.weight !== undefined) node.weight = mod.weight;
          return node;
        }

        function items(list, optsOrRender, maybeRender) {
          const fn = typeof optsOrRender === "function" ? optsOrRender : maybeRender;
          if (!Array.isArray(list) || typeof fn !== "function") return [];
          return list.map((item, idx) => fn(item, idx)).filter(Boolean);
        }

        function Text(text, arg2, arg3) {
          let mod = {}, opts = {};
          if (__isMod(arg2)) { mod = arg2.__props; opts = arg3 || {}; }
          else if (__isOpts(arg2)) { opts = arg2; }
          const node = {
            type: "text",
            text: String(text === null || text === undefined ? "" : text),
            fontSize: Math.round(opts.fontSize || 14),
            fontWeight: opts.fontWeight || "normal",
            letterSpacing: Number(opts.letterSpacing || 0),
            color: __color(opts.color) || "onSurface",
            maxLines: Math.round(opts.maxLines || 3)
          };
          if (opts.textAlign) node.textAlign = opts.textAlign;
          if (mod.onTap || opts.onTap) node.onTap = __normalizeAction(mod.onTap || opts.onTap);
          return node;
        }

        function Spacer(arg) {
          const mod = __isMod(arg) ? arg.__props : (arg || {});
          const node = { type: "spacer", width: mod.width || 0, height: mod.height || 0 };
          if (mod.weight !== undefined) node.weight = mod.weight;
          return node;
        }

        function Dots(arg1, arg2) {
          let mod = {}, opts = {};
          if (__isMod(arg1)) { mod = arg1.__props; opts = arg2 || {}; }
          else { opts = arg1 || {}; }
          const dataArr = Array.isArray(opts.data) ? opts.data.map(v => v ? 1 : 0) : null;
          const total = dataArr ? dataArr.length : Math.round(opts.total || 15);
          const cols = Math.max(1, Math.round(opts.columns || 5));
          const dotSize = opts.dotSize ? Math.round(opts.dotSize) : (cols <= 5 ? 18 : cols <= 7 ? 14 : 11);
          const gap = typeof opts.gap === "number"
            ? (opts.gap <= 1 ? Math.max(4, Math.round(dotSize * opts.gap)) : Math.round(opts.gap))
            : 6;
          const node = {
            type: "dot_grid",
            total,
            filled: opts.filled !== undefined ? String(opts.filled) : "0",
            columns: cols,
            activeColor: __color(opts.color || opts.activeColor) || "primary",
            inactiveColor: __color(opts.empty || opts.inactiveColor) || "surfaceContainerHighest",
            dotSize,
            gap
          };
          if (dataArr) node.data = dataArr;
          if (opts.interactiveStatePrefix) node.interactiveStatePrefix = String(opts.interactiveStatePrefix);
          if (opts.onTapAction) node.onTapActionName = String(opts.onTapAction);
          return node;
        }

        function Button(label, arg2, arg3) {
          let mod = {}, opts = {};
          if (__isMod(arg2)) { mod = arg2.__props; opts = arg3 || {}; }
          else if (__isOpts(arg2)) { opts = arg2; }
          const tap = __normalizeAction(opts.onTap || mod.onTap) || action("click", label);
          const node = {
            type: "button",
            label: String(label),
            backgroundColor: __color(opts.backgroundColor || mod.backgroundColor) || "primaryContainer",
            textColor: __color(opts.textColor || opts.color) || "onPrimaryContainer",
            cornerRadius: opts.cornerRadius !== undefined ? Math.round(opts.cornerRadius) : 999,
            fontSize: Math.round(opts.fontSize || 14),
            paddingHorizontal: Math.round(opts.paddingHorizontal || 14),
            paddingVertical: Math.round(opts.paddingVertical || 8),
            onTap: tap
          };
          if (mod.weight !== undefined) node.weight = mod.weight;
          return node;
        }

        function Checkbox(label, arg2, arg3) {
          let opts = {};
          if (typeof arg2 === "string") { opts = Object.assign({ stateKey: arg2 }, arg3 || {}); }
          else if (__isOpts(arg2)) { opts = arg2; }
          return {
            type: "checkbox",
            label: String(label),
            stateKey: String(opts.stateKey || "checked"),
            checkedColor: __color(opts.checkedColor) || "primary",
            uncheckedColor: __color(opts.uncheckedColor) || "surfaceContainerHighest",
            textColor: __color(opts.textColor) || "onSurface",
            fontSize: Math.round(opts.fontSize || 14)
          };
        }

        function ProgressBar(progress, arg2, arg3) {
          let opts = {};
          if (__isMod(arg2)) opts = arg3 || {};
          else if (__isOpts(arg2)) opts = arg2;
          return {
            type: "progress_bar",
            progress: String(progress),
            max: Number(opts.max || 100),
            color: __color(opts.color) || "primary",
            backgroundColor: __color(opts.backgroundColor || opts.trackColor) || "surfaceContainerHighest",
            height: Math.round(opts.height || 12)
          };
        }

        function Badge(text, arg2, arg3) {
          let mod = {}, opts = {};
          if (__isMod(arg2)) { mod = arg2.__props; opts = arg3 || {}; }
          else if (__isOpts(arg2)) opts = arg2;
          const node = {
            type: "badge",
            text: String(text),
            backgroundColor: __color(opts.backgroundColor || mod.backgroundColor) || "tertiaryContainer",
            textColor: __color(opts.textColor || opts.color) || "onTertiaryContainer",
            cornerRadius: opts.cornerRadius !== undefined ? Math.round(opts.cornerRadius) : 999
          };
          if (mod.onTap || opts.onTap) node.onTap = __normalizeAction(mod.onTap || opts.onTap);
          return node;
        }

        function Image(url, arg2, arg3) {
          let mod = {}, opts = {};
          if (__isMod(arg2)) {
            mod = arg2.__props || {};
            if (__isOpts(arg3)) opts = arg3;
          } else if (__isOpts(arg2)) {
            opts = arg2;
            if (__isMod(arg3)) mod = arg3.__props || {};
          } else if (__isOpts(arg3)) {
            opts = arg3;
          } else if (__isMod(arg3)) {
            mod = arg3.__props || {};
          }
          const rawW = opts.width !== undefined ? Number(opts.width)
            : (opts.size !== undefined ? Number(opts.size)
              : (mod.width !== undefined ? Number(mod.width) : 40));
          const rawH = opts.height !== undefined ? Number(opts.height)
            : (opts.size !== undefined ? Number(opts.size)
              : (mod.height !== undefined ? Number(mod.height) : 40));
          const w = (Number.isFinite(rawW) && rawW > 0) ? Math.round(rawW) : 40;
          const h = (Number.isFinite(rawH) && rawH > 0) ? Math.round(rawH) : 40;
          const cornerRadius = opts.cornerRadius !== undefined
            ? Math.round(Number(opts.cornerRadius) || 0)
            : (mod.cornerRadius !== undefined ? Math.round(Number(mod.cornerRadius) || 0) : 12);
          const node = {
            type: "Image",
            url: url === null || url === undefined ? "" : String(url),
            width: w,
            height: h,
            cornerRadius: cornerRadius,
            contentScale: opts.contentScale ? String(opts.contentScale) : "fit"
          };
          if (mod.padding !== undefined) node.padding = mod.padding;
          if (mod.backgroundColor !== undefined) node.backgroundColor = mod.backgroundColor;
          if (mod.weight !== undefined) node.weight = mod.weight;
          if (mod.onTap || opts.onTap) node.onTap = __normalizeAction(mod.onTap || opts.onTap);
          return node;
        }

        var widget = null;
        var __glc_out = "";
    """.trimIndent()
}
