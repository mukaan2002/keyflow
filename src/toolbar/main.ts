import "./toolbar.css";
import { listen } from "@tauri-apps/api/event";
import { api, LANGUAGES, type Mode, type SessionInfo, type Settings, type ToolbarPayload } from "../shared/ipc";
import { buildSegments, changeCount, changeRatio, resolve, type Segment } from "../shared/diff";
import { initTheme } from "../shared/theme";

type Status = "idle" | "streaming" | "done" | "error";
type Menu = "tone" | "translate" | null;

const isMac = navigator.userAgent.includes("Mac");
const MOD = isMac ? "⌘" : "Ctrl+";

const card = document.getElementById("card")!;
let settings: Settings | null = null;

const s = {
  session: null as SessionInfo | null,
  mode: null as Mode | null,
  status: "idle" as Status,
  stream: "",
  result: "",
  segments: [] as Segment[],
  view: "diff" as "diff" | "clean",
  menu: null as Menu,
  menuFocus: 0,
  error: "",
  run: 0,
  noticeTimer: 0,
};

const TONES: { mode: Mode; label: string; hint: string }[] = [
  { mode: "professional", label: "Professional", hint: "work" },
  { mode: "casual", label: "Friendly", hint: "casual" },
  { mode: "academic", label: "Academic", hint: "formal" },
  { mode: "native", label: "Native speaker", hint: "idiomatic" },
  { mode: "expand", label: "Expand", hint: "more detail" },
];

const MODE_LABEL: Record<Mode, string> = {
  fix: "Fix", improve: "Improve", professional: "Professional", casual: "Friendly", academic: "Academic",
  shorten: "Shorten", expand: "Expand", translate: "Translate", native: "Native speaker",
};

const esc = (t: string) => t.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]!);

// ------------------------------------------------------------------ rendering

function render() {
  card.hidden = false;
  card.className = "card";
  const sess = s.session!;
  const toneActive = TONES.some((t) => t.mode === s.mode);
  const ctx = sess.context?.label;
  const lang = sess.language?.confident ? sess.language.name : null;

  card.innerHTML = `
    <div class="bar" role="toolbar" aria-label="Writing actions">
      ${btn("fix", `<span class="spark"></span>Fix`, "1")}
      ${btn("improve", "Improve", "2")}
      <div class="menu-wrap">
        <button class="btn ${toneActive || s.menu === "tone" ? "active" : ""}" data-menu="tone" aria-haspopup="menu" title="Tone (3)">Tone <span class="chev">▼</span></button>
      </div>
      ${btn("shorten", "Shorten", "4")}
      <div class="menu-wrap">
        <button class="btn ${s.mode === "translate" || s.menu === "translate" ? "active" : ""}" data-menu="translate" aria-haspopup="menu" title="Translate (5)">Translate <span class="chev">▼</span></button>
      </div>
      <span class="grow"></span>
      ${ctx ? `<span class="chip" title="Writing in ${esc(sess.app_name)}">${esc(ctx)}</span>` : ""}
      ${lang ? `<span class="chip" title="Detected language">${esc(lang)}</span>` : ""}
      <button class="btn icon-btn" data-action="settings" title="Settings">⚙︎</button>
    </div>
    ${s.menu === "tone" ? menuHtml(TONES.map((t, i) => ({ id: t.mode, label: t.label, hint: String(i + 1) }))) : ""}
    ${s.menu === "translate" ? menuHtml(translateOptions()) : ""}
    ${previewHtml()}
  `;
  card.querySelector(".menu .focus")?.scrollIntoView({ block: "nearest", inline: "nearest" });
  fit();
}

function btn(mode: Mode, label: string, num: string) {
  return `<button class="btn ${s.mode === mode ? "active" : ""}" data-mode="${mode}" title="${MODE_LABEL[mode]} (${num})">${label}</button>`;
}

function translateOptions() {
  const current = settings?.translate_target ?? s.session?.translate_target ?? "English";
  const rest = LANGUAGES.filter((l) => l !== current);
  return [current, ...rest].map((l) => ({ id: `lang:${l}`, label: l, hint: "" }));
}

function menuHtml(items: { id: string; label: string; hint: string }[]) {
  // Rendered as a second row (not a dropdown) so the window never has to grow around a popup.
  return `<div class="menu" role="menu">${items
    .map((it, i) => `<button role="menuitem" data-item="${esc(it.id)}" class="${i === s.menuFocus ? "focus" : ""}">${esc(it.label)}${it.hint ? `<span class="hint">${esc(it.hint)}</span>` : ""}</button>`)
    .join("")}</div>`;
}

function previewHtml(): string {
  if (s.status === "idle") return "";
  if (s.status === "error") {
    return `<div class="preview"><div class="error"><span>${esc(s.error)}</span>
      <span>${s.error.includes("Settings") || s.error.includes("API key") ? `<button class="btn" data-action="settings">Open Settings</button>` : `<button class="btn" data-action="retry">Retry</button>`}</span></div></div>`;
  }
  let body: string;
  if (s.status === "streaming") {
    body = s.stream
      ? `<div class="preview-text streaming">${esc(s.stream)}<span class="caret"></span></div>`
      : `<div class="skeleton" aria-label="Working"><i></i><i></i><i></i></div>`;
  } else if (changeCount(s.segments) === 0) {
    body = `<div class="preview-text"><div class="ok-line">✓ Looks good. No changes needed.</div></div>`;
  } else if (s.view === "diff") {
    body = `<div class="preview-text" title="Click a change to keep the original">${s.segments
      .map((seg) =>
        seg.kind === "same"
          ? esc(seg.text)
          : `<span class="change ${seg.accepted ? "" : "rejected"}" data-change="${seg.id}">${seg.removed ? `<span class="del">${esc(seg.removed)}</span>` : ""}${seg.added ? `<span class="ins">${esc(seg.added)}</span>` : ""}</span>`,
      )
      .join("")}</div>`;
  } else {
    body = `<div class="preview-text">${esc(resolve(s.segments))}</div>`;
  }

  const done = s.status === "done";
  const n = changeCount(s.segments);
  const kept = s.segments.filter((x) => x.kind === "change" && x.accepted).length;
  const meta = !done ? "Writing…" : n === 0 ? "" : kept === n ? `${n} change${n > 1 ? "s" : ""}` : `${kept} of ${n} changes`;
  return `<div class="preview">${body}</div>
    <div class="foot">
      <button class="accept" data-action="accept" ${done && n > 0 && kept > 0 ? "" : "disabled"}>Replace <kbd>↵</kbd></button>
      <button class="btn" data-action="copy" ${done ? "" : "disabled"} title="Copy (${MOD}C)">Copy</button>
      <button class="btn" data-action="alt" ${done ? "" : "disabled"} title="Another version (R)">↻ Alternative</button>
      ${done && n > 0 ? `<button class="btn toggle-view" data-action="view" title="Toggle view (D)">${s.view === "diff" ? "Clean" : "Changes"}</button>` : ""}
      <span class="grow"></span>
      <span class="meta">${meta}</span>
    </div>`;
}

function renderNotice(title: string, detail: string) {
  card.hidden = false;
  card.className = "card notice";
  card.innerHTML = `<div class="notice-body"><span class="spark"></span><div><strong>${esc(title)}</strong><span>${esc(detail)}</span></div></div>`;
  fit();
  clearTimeout(s.noticeTimer);
  s.noticeTimer = window.setTimeout(() => api.dismiss(true), 2200);
}

/** Tell Rust how big the window must be (card + shadow padding + open menu). */
function fit() {
  requestAnimationFrame(() => {
    const r = card.getBoundingClientRect();
    api.fitToolbar(Math.ceil(r.right + 14), Math.ceil(r.bottom + 14));
  });
}

// ------------------------------------------------------------------ actions

async function run(mode: Mode, alternativeTo?: string) {
  if (!s.session) return;
  const id = ++s.run;
  Object.assign(s, { mode, status: "streaming", stream: "", result: "", segments: [], error: "", menu: null });
  render();
  try {
    const result = await api.runMode(
      mode,
      (ev) => {
        if (id !== s.run) return;
        s.stream = ev.type === "reset" ? "" : s.stream + ev.text;
        updateStream();
      },
      alternativeTo,
    );
    if (id !== s.run) return;
    s.result = result;
    s.segments = buildSegments(s.session.text, result);
    // Heavy rewrites read better as clean text than as a wall of strike-through.
    s.view = mode === "fix" || changeRatio(s.session.text, s.segments) < 0.45 ? "diff" : "clean";
    s.status = "done";
  } catch (e) {
    if (id !== s.run) return;
    const msg = String(e);
    if (msg === "cancelled") return;
    s.status = "error";
    s.error = msg;
  }
  render();
}

/** Cheap incremental update while streaming (avoid re-rendering the bar). */
function updateStream() {
  const el = card.querySelector(".preview-text.streaming, .skeleton");
  if (!el) return render();
  if (el.classList.contains("skeleton")) return render();
  el.innerHTML = `${esc(s.stream)}<span class="caret"></span>`;
  el.scrollTop = el.scrollHeight;
  fit();
}

function finalText() {
  return s.view === "diff" ? resolve(s.segments) : resolve(s.segments.map((x) => (x.kind === "change" ? { ...x, accepted: true } : x)));
}

async function accept() {
  if (s.status !== "done" || changeCount(s.segments) === 0) return;
  try {
    await api.applyReplacement(finalText());
  } catch (e) {
    s.status = "error";
    s.error = String(e);
    render();
  }
}

function copy() {
  if (s.status === "done") api.copyResult(finalText());
}

function openMenu(menu: Menu) {
  s.menu = s.menu === menu ? null : menu;
  s.menuFocus = 0;
  render();
}

async function pickMenuItem(id: string) {
  if (id.startsWith("lang:")) {
    const lang = id.slice(5);
    if (settings && settings.translate_target !== lang) {
      settings = await api.saveSettings({ ...settings, translate_target: lang }).catch(() => settings);
    }
    return run("translate");
  }
  return run(id as Mode);
}

// ------------------------------------------------------------------ events

card.addEventListener("click", (e) => {
  const t = (e.target as HTMLElement).closest<HTMLElement>("[data-mode],[data-menu],[data-item],[data-action],[data-change]");
  if (!t) {
    if (s.menu) openMenu(null);
    return;
  }
  if (t.dataset.mode) return run(t.dataset.mode as Mode);
  if (t.dataset.menu) return openMenu(t.dataset.menu as Menu);
  if (t.dataset.item) return pickMenuItem(t.dataset.item);
  if (t.dataset.change) {
    const seg = s.segments.find((x) => x.kind === "change" && x.id === Number(t.dataset.change));
    if (seg?.kind === "change") seg.accepted = !seg.accepted;
    return render();
  }
  switch (t.dataset.action) {
    case "accept": return accept();
    case "copy": return copy();
    case "alt": return s.mode && run(s.mode, s.result);
    case "retry": return s.mode && run(s.mode);
    case "view": s.view = s.view === "diff" ? "clean" : "diff"; return render();
    case "settings": return api.openSettings();
  }
});

document.addEventListener("keydown", (e) => {
  if (card.classList.contains("notice")) {
    api.dismiss(true);
    return;
  }
  if (!s.session) return;
  const mod = isMac ? e.metaKey : e.ctrlKey;

  if (s.menu) {
    const items = [...card.querySelectorAll<HTMLElement>(".menu [data-item]")];
    if (["ArrowDown", "ArrowUp", "ArrowRight", "ArrowLeft", "Tab"].includes(e.key)) {
      e.preventDefault();
      const fwd = e.key === "ArrowDown" || e.key === "ArrowRight" || (e.key === "Tab" && !e.shiftKey);
      s.menuFocus = (s.menuFocus + (fwd ? 1 : -1) + items.length) % items.length;
      items.forEach((el, i) => el.classList.toggle("focus", i === s.menuFocus));
      items[s.menuFocus]?.scrollIntoView({ block: "nearest", inline: "nearest" });
      return;
    }
    if (e.key === "Enter") {
      e.preventDefault();
      const id = items[s.menuFocus]?.dataset.item;
      if (id) pickMenuItem(id);
      return;
    }
    if (e.key === "Escape") {
      e.preventDefault();
      return openMenu(null);
    }
    if (/^[1-9]$/.test(e.key) && s.menu === "tone") {
      const t = TONES[Number(e.key) - 1];
      if (t) run(t.mode);
      return;
    }
    return;
  }

  if (e.key === "Escape") return void api.dismiss(true);
  if (e.key === "Enter" && !e.shiftKey) {
    e.preventDefault();
    return void accept();
  }
  if (mod && e.key.toLowerCase() === "c" && !window.getSelection()?.toString()) {
    e.preventDefault();
    return copy();
  }
  if (mod || e.altKey) return;
  switch (e.key.toLowerCase()) {
    case "1": return void run("fix");
    case "2": return void run("improve");
    case "3": return openMenu("tone");
    case "4": return void run("shorten");
    case "5": return openMenu("translate");
    case "r": if (s.status === "done" && s.mode) run(s.mode, s.result); return;
    case "d": if (s.status === "done") { s.view = s.view === "diff" ? "clean" : "diff"; render(); } return;
    case "arrowright":
    case "arrowleft": {
      const btns = [...card.querySelectorAll<HTMLElement>(".bar .btn")];
      const i = btns.indexOf(document.activeElement as HTMLElement);
      const next = e.key === "ArrowRight" ? i + 1 : i - 1;
      btns[(next + btns.length) % btns.length]?.focus();
      e.preventDefault();
    }
  }
});

listen<ToolbarPayload>("toolbar:show", (e) => {
  const p = e.payload;
  clearTimeout(s.noticeTimer);
  if (p.kind === "notice") return renderNotice(p.title, p.detail);
  const { kind: _kind, ...session } = p;
  s.run++; // drop any stream from a previous selection
  Object.assign(s, { session, mode: null, status: "idle", stream: "", result: "", segments: [], menu: null, error: "" });
  const auto = session.auto_mode as Mode | "none";
  if (auto === "fix" || auto === "improve") run(auto);
  else render();
});

listen<Settings>("settings:changed", (e) => (settings = e.payload));

api.getSettings().then((st) => {
  settings = st;
  initTheme(st.theme);
});
