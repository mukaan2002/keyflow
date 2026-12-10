import "./settings.css";
import { listen } from "@tauri-apps/api/event";
import { api, LANGUAGES, type KeyStatus, type Meta, type Settings, type Stats } from "../shared/ipc";
import { initTheme, setTheme } from "../shared/theme";
import { fromEvent, pretty } from "../shared/shortcut";

type Page = "general" | "writing" | "shortcut" | "privacy" | "stats";

const app = document.getElementById("app")!;
let st!: Settings;
let meta!: Meta;
let key!: KeyStatus;
let stats: Stats | null = null;
let page: Page = "general";
let paused = false;
let recording = false;
let shortcutError = "";
let testResult: { ok: boolean; text: string } | null = null;
let testing = false;

const esc = (t: string) => t.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]!);

const PAGES: { id: Page; label: string }[] = [
  { id: "general", label: "General" },
  { id: "writing", label: "Writing" },
  { id: "shortcut", label: "Shortcut" },
  { id: "privacy", label: "Privacy" },
  { id: "stats", label: "Statistics" },
];

// ------------------------------------------------------------------ helpers

function toggle(path: string, on: boolean) {
  return `<label class="switch"><input type="checkbox" data-bool="${path}" ${on ? "checked" : ""}><span></span></label>`;
}
function select(path: string, value: string, options: [string, string][]) {
  return `<select data-str="${path}">${options.map(([v, l]) => `<option value="${esc(v)}" ${v === value ? "selected" : ""}>${esc(l)}</option>`).join("")}</select>`;
}
function row(label: string, desc: string, control: string) {
  return `<div class="row"><div class="label"><strong>${label}</strong>${desc ? `<span>${desc}</span>` : ""}</div>${control}</div>`;
}
function chips(listPath: string, items: string[], placeholder: string, empty: string) {
  return `<div class="row stack">
    <div class="chips">${items.length ? items.map((it, i) => `<span class="c">${esc(it)}<button data-remove="${listPath}" data-index="${i}" aria-label="Remove ${esc(it)}">×</button></span>`).join("") : `<span class="empty">${empty}</span>`}</div>
    <form class="add" data-add="${listPath}"><input type="text" placeholder="${esc(placeholder)}" /><button class="b" type="submit">Add</button></form>
  </div>`;
}
function get(path: string): unknown {
  return path.split(".").reduce<any>((o, k) => o?.[k], st);
}
function set(path: string, value: unknown) {
  const keys = path.split(".");
  const last = keys.pop()!;
  const obj = keys.reduce<any>((o, k) => o[k], st);
  obj[last] = value;
}

let toastTimer = 0;
function toast(msg: string) {
  let t = document.querySelector<HTMLElement>(".toast");
  if (!t) {
    t = document.createElement("div");
    t.className = "toast";
    document.body.appendChild(t);
  }
  t.textContent = msg;
  t.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => t!.classList.remove("show"), 1600);
}

async function save(msg = "Saved") {
  try {
    st = await api.saveSettings(st);
    toast(msg);
  } catch (e) {
    toast(String(e));
    st = await api.getSettings();
  }
  render();
}

// ------------------------------------------------------------------ pages

function general(): string {
  const anthropic = st.ai.provider === "anthropic";
  const needsAx = meta.os === "macos" && !meta.accessibility;
  return `
    <h1>General</h1><p class="sub">Select text anywhere, press ${pretty(st.shortcut, meta.os).join(meta.os === "macos" ? "" : "+")}, and Keyflow suggests a better version.</p>
    ${needsAx ? `<div class="banner"><div style="flex:1"><strong>Allow Accessibility access</strong><span class="note">macOS needs this so Keyflow can copy your selection, paste the result and skip password fields. Turn on Keyflow in Privacy &amp; Security › Accessibility, then come back.</span></div><button class="b primary" data-action="ax">Open Settings</button></div>` : ""}
    <div class="group"><h2>AI engine</h2><div class="rows">
      ${row("Provider", anthropic ? "Claude by Anthropic. Text is sent over HTTPS only when you run an action." : "A local model through Ollama. Nothing leaves this computer.",
        `<div class="seg" data-seg="ai.provider">${[["anthropic", "Claude"], ["ollama", "Local (Ollama)"]].map(([v, l]) => `<button data-val="${v}" class="${st.ai.provider === v ? "on" : ""}">${l}</button>`).join("")}</div>`)}
      ${anthropic ? `
        ${row("Model", "Opus gives the best rewrites; Haiku is quickest and cheapest.", select("ai.model", st.ai.model, meta.models))}
        <div class="row stack">
          <div class="label"><strong>API key</strong><span>${key.present ? `Saved in your ${key.source === "environment" ? "environment (ANTHROPIC_API_KEY)" : meta.os === "macos" ? "Keychain" : meta.os === "windows" ? "Windows Credential Manager" : "local credential file"} · ends in <span class="mono">${esc(key.hint ?? "")}</span>` : `Create one at console.anthropic.com › API keys. It's stored in your OS keychain, never in a file.`}</span></div>
          <form class="add" data-form="key"><input type="password" autocomplete="off" spellcheck="false" placeholder="${key.present ? "Paste a new key to replace it" : "sk-ant-…"}" />
            <button class="b primary" type="submit">Save key</button>
            ${key.present && key.source === "keychain" ? `<button class="b ghost" type="button" data-action="remove-key">Remove</button>` : ""}
          </form>
        </div>` : `
        ${row("Ollama address", "", `<input type="url" data-str="ai.ollama_url" value="${esc(st.ai.ollama_url)}" style="width:220px">`)}
        ${row("Model", "Any chat model you've pulled, e.g. llama3.2 or qwen2.5.", `<input type="text" data-str="ai.ollama_model" value="${esc(st.ai.ollama_model)}" style="width:220px">`)}`}
      ${row("Test connection", testResult ? `<span class="${testResult.ok ? "ok" : "bad"}">${esc(testResult.text)}</span>` : "Runs a one-line Fix to check everything works.",
        `<button class="b" data-action="test" ${testing ? "disabled" : ""}>${testing ? "Testing…" : "Test"}</button>`)}
    </div></div>
    <div class="group"><h2>Appearance & startup</h2><div class="rows">
      ${row("Theme", "", `<div class="seg" data-seg="theme">${[["system", "System"], ["light", "Light"], ["dark", "Dark"]].map(([v, l]) => `<button data-val="${v}" class="${st.theme === v ? "on" : ""}">${l}</button>`).join("")}</div>`)}
      ${row("Launch at login", "Start Keyflow quietly in the background.", toggle("launch_at_login", st.launch_at_login))}
      ${row("Pause Keyflow", "Turns the shortcut off until you resume.", `<label class="switch"><input type="checkbox" data-action="pause" ${paused ? "checked" : ""}><span></span></label>`)}
    </div></div>`;
}

function writing(): string {
  const styles: [string, string][] = [["auto", "Adapt to the app"], ["professional", "Professional"], ["casual", "Casual"], ["academic", "Academic"]];
  return `
    <h1>Writing</h1><p class="sub">How Keyflow rewrites your text.</p>
    <div class="group"><h2>Defaults</h2><div class="rows">
      ${row("Default style", "Used by Fix and Improve. “Adapt” is casual in chats, professional in email.", select("default_style", st.default_style, styles))}
      ${row("When the toolbar opens", "Run an action straight away so the suggestion is ready.", select("auto_mode", st.auto_mode, [["fix", "Fix grammar & spelling"], ["improve", "Improve"], ["none", "Wait for me"]]))}
      ${row("Translate to", "Default target for Translate.", select("translate_target", st.translate_target, LANGUAGES.map((l) => [l, l])))}
      ${row("Preferred language", "Language detection is automatic; this is only a fallback.", select("preferred_language", st.preferred_language, LANGUAGES.map((l) => [l, l])))}
    </div></div>
    <div class="group"><h2>Personal dictionary</h2><div class="rows">
      ${chips("dictionary", st.dictionary, "Add a name, brand or term", "Words here are never changed.")}
    </div></div>
    <div class="group"><h2>App-specific style</h2><div class="rows">
      ${st.app_styles.map((a, i) => row(esc(a.app), "", `${select(`app_styles.${i}.style`, a.style, styles.slice(1))}<button class="b ghost" data-remove="app_styles" data-index="${i}">Remove</button>`)).join("")}
      <div class="row"><form class="add" data-form="app-style" style="flex:1"><input type="text" placeholder="App name, e.g. Slack or Outlook" />${select("_new_style", "professional", styles.slice(1))}<button class="b" type="submit">Add</button></form></div>
    </div></div>`;
}

function shortcut(): string {
  const keys = pretty(st.shortcut, meta.os);
  return `
    <h1>Shortcut</h1><p class="sub">Press it after selecting text in any app.</p>
    <div class="group"><div class="rows">
      <div class="row stack">
        <div class="label"><strong>Open Keyflow</strong><span>Click, then press the new combination. Esc cancels.</span></div>
        <div><div class="recorder ${recording ? "rec" : ""}" tabindex="0" data-action="record">${recording ? "Press keys…" : `<span class="keys">${keys.map((k) => `<kbd>${esc(k)}</kbd>`).join("")}</span><span class="note">Change</span>`}</div></div>
        ${shortcutError ? `<div class="hint-err">${esc(shortcutError)}</div>` : ""}
        ${st.shortcut !== meta.default_shortcut ? `<div><button class="b ghost" data-action="reset-shortcut">Reset to ${esc(pretty(meta.default_shortcut, meta.os).join(meta.os === "macos" ? "" : "+"))}</button></div>` : ""}
      </div>
    </div></div>
    <div class="group"><h2>Inside the toolbar</h2><div class="rows">
      ${[["↵", "Replace the selection"], ["1 – 5", "Fix · Improve · Tone · Shorten · Translate"], ["R", "Another version"], ["D", "Switch between changes and clean text"], [meta.os === "macos" ? "⌘C" : "Ctrl+C", "Copy instead of replacing"], ["Esc", "Close"]]
        .map(([k, d]) => row(d, "", `<kbd>${k}</kbd>`)).join("")}
      ${row("Undo a replacement", "Use the app's own undo, or “Undo last replacement” in the Keyflow menu.", `<kbd>${meta.os === "macos" ? "⌘Z" : "Ctrl+Z"}</kbd>`)}
    </div></div>`;
}

function privacy(): string {
  return `
    <h1>Privacy</h1><p class="sub">Keyflow only reads text when you press the shortcut, and only the selection.</p>
    <div class="group"><h2>Protection</h2><div class="rows">
      ${row("Skip password fields", "Never read text from password or secure-entry fields.", toggle("privacy.skip_secure_fields", st.privacy.skip_secure_fields))}
      ${row("Share app name with the AI", "Lets Keyflow match the tone of Gmail, Slack, WhatsApp… Only the app/site name is sent.", toggle("privacy.share_app_context", st.privacy.share_app_context))}
      ${row("Keep usage statistics", "Counts only (actions, words). Never the text itself. Stored on this computer.", toggle("privacy.collect_stats", st.privacy.collect_stats))}
    </div></div>
    <div class="group"><h2>Excluded apps</h2><div class="rows">
      ${chips("privacy.excluded_apps", st.privacy.excluded_apps, "App name or bundle id, e.g. Banking", "Keyflow works everywhere.")}
    </div></div>
    <div class="group"><h2>What happens to your text</h2><div class="rows"><div class="row stack note">
      <div>• Keyflow does not log keystrokes. It copies your selection only when you press the shortcut, then restores your clipboard.</div>
      <div>• ${st.ai.provider === "anthropic" ? "The selection, the action, the detected language and (if enabled) the app name are sent to Anthropic's API over encrypted HTTPS. Keyflow itself stores none of it." : "Text is processed by your local Ollama server and never leaves this computer."}</div>
      <div>• Your API key is kept in the operating system's secure credential store.</div>
    </div></div></div>`;
}

function statsPage(): string {
  if (!stats) return `<h1>Statistics</h1><p class="sub">Loading…</p>`;
  const runs = Object.values(stats.runs).reduce((a, b) => a + b, 0);
  const modeRows = Object.entries(stats.runs).sort((a, b) => b[1] - a[1]);
  const max = Math.max(1, ...modeRows.map((r) => r[1]));
  const apps = Object.entries(stats.apps).sort((a, b) => b[1] - a[1]).slice(0, 6);
  const amax = Math.max(1, ...apps.map((r) => r[1]));
  const bars = (rows: [string, number][], m: number) => rows.map(([k, v]) =>
    `<div class="r" title="${esc(k)}: ${v}"><span>${esc(k[0].toUpperCase() + k.slice(1))}</span><span class="t"><i style="width:${(v / m) * 100}%"></i></span><span class="n">${v}</span></div>`).join("");
  return `
    <h1>Statistics</h1><p class="sub">Stored only on this computer. ${st.privacy.collect_stats ? "" : "Collection is off in Privacy."}</p>
    <div class="tiles">
      <div class="tile"><div class="v">${stats.replacements.toLocaleString()}</div><div class="k">Replacements</div></div>
      <div class="tile"><div class="v">${stats.words_improved.toLocaleString()}</div><div class="k">Words improved</div></div>
      <div class="tile"><div class="v">${runs.toLocaleString()}</div><div class="k">AI actions</div></div>
    </div>
    <div class="group"><h2>Actions by mode</h2><div class="rows">${modeRows.length ? `<div class="bars">${bars(modeRows, max)}</div>` : `<div class="row note">Nothing yet. Select some text and press the shortcut.</div>`}</div></div>
    ${apps.length ? `<div class="group"><h2>Where you use Keyflow</h2><div class="rows"><div class="bars">${bars(apps, amax)}</div></div></div>` : ""}
    <div class="group"><button class="b ghost" data-action="reset-stats">Reset statistics</button></div>`;
}

// ------------------------------------------------------------------ render

function render() {
  const needsKey = st.ai.provider === "anthropic" && !key.present;
  const needsAx = meta.os === "macos" && !meta.accessibility;
  const body = { general, writing, shortcut, privacy, stats: statsPage }[page]();
  app.innerHTML = `
    <nav class="side" data-tauri-drag-region>
      <div class="brand" data-tauri-drag-region><span class="logo"><i></i></span>Keyflow</div>
      ${PAGES.map((p) => `<button class="nav ${p.id === page ? "active" : ""}" data-page="${p.id}">${p.label}${p.id === "general" && (needsKey || needsAx) ? `<span class="dot" title="Setup needed"></span>` : ""}</button>`).join("")}
      <div class="foot"><span>Keyflow ${esc(meta.version)}${paused ? " · Paused" : ""}</span></div>
    </nav>
    <main class="main">${body}</main>`;
  if (recording) app.querySelector<HTMLElement>(".recorder")?.focus();
}

// ------------------------------------------------------------------ events

app.addEventListener("click", async (e) => {
  const t = e.target as HTMLElement;
  const nav = t.closest<HTMLElement>("[data-page]");
  if (nav) {
    page = nav.dataset.page as Page;
    if (page === "stats") stats = await api.getStats();
    return render();
  }
  const segBtn = t.closest<HTMLElement>("[data-seg] button");
  if (segBtn) {
    const path = segBtn.parentElement!.dataset.seg!;
    set(path, segBtn.dataset.val);
    if (path === "theme") setTheme(st.theme);
    testResult = null;
    return save();
  }
  const rm = t.closest<HTMLElement>("[data-remove]");
  if (rm) {
    (get(rm.dataset.remove!) as unknown[]).splice(Number(rm.dataset.index), 1);
    return save("Removed");
  }
  const action = t.closest<HTMLElement>("[data-action]")?.dataset.action;
  switch (action) {
    case "ax":
      await api.requestAccessibility();
      return;
    case "test":
      testing = true; testResult = null; render();
      try { testResult = { ok: true, text: `Works: “${await api.testAi()}”` }; }
      catch (err) { testResult = { ok: false, text: String(err) }; }
      testing = false;
      return render();
    case "remove-key":
      key = await api.setApiKey(null);
      toast("Key removed");
      return render();
    case "record":
      recording = true; shortcutError = "";
      return render();
    case "reset-shortcut":
      st.shortcut = meta.default_shortcut;
      return save("Shortcut updated");
    case "reset-stats":
      stats = await api.resetStats();
      return render();
  }
});

app.addEventListener("change", (e) => {
  const t = e.target as HTMLInputElement;
  if (t.dataset.action === "pause") {
    api.setPaused(t.checked).then((p) => { paused = p; render(); }).catch((err) => toast(String(err)));
    return;
  }
  if (t.dataset.bool) {
    set(t.dataset.bool, t.checked);
    return save();
  }
  if (t.dataset.str && !t.dataset.str.startsWith("_")) {
    set(t.dataset.str, t.value);
    testResult = null;
    return save();
  }
});

app.addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.target as HTMLFormElement;
  const input = form.querySelector<HTMLInputElement>("input")!;
  const value = input.value.trim();
  if (!value) return;
  if (form.dataset.form === "key") {
    try {
      key = await api.setApiKey(value);
      st.onboarded = true;
      await save("Key saved");
    } catch (err) {
      toast(String(err));
    }
    return;
  }
  if (form.dataset.form === "app-style") {
    const style = form.querySelector<HTMLSelectElement>("select")!.value;
    st.app_styles.push({ app: value, style });
    return save("Added");
  }
  if (form.dataset.add) {
    const list = get(form.dataset.add) as string[];
    if (!list.some((x) => x.toLowerCase() === value.toLowerCase())) list.push(value);
    return save("Added");
  }
});

document.addEventListener("keydown", (e) => {
  if (!recording) return;
  e.preventDefault();
  if (e.key === "Escape") {
    recording = false;
    return render();
  }
  const r = fromEvent(e);
  if (!r) return;
  recording = false;
  if ("error" in r) {
    shortcutError = r.error;
    return render();
  }
  const previous = st.shortcut;
  st.shortcut = r.accelerator;
  api.saveSettings(st)
    .then((saved) => { st = saved; shortcutError = ""; toast("Shortcut updated"); render(); })
    .catch((err) => { st.shortcut = previous; shortcutError = String(err); render(); });
});

listen<string>("settings:navigate", (e) => {
  page = (e.payload === "permissions" ? "general" : e.payload) as Page;
  refreshMeta();
});
listen<boolean>("paused:changed", (e) => { paused = e.payload; render(); });
listen<Settings>("settings:changed", (e) => { st = e.payload; if (!recording) render(); });

// Re-check permissions when the user comes back from System Settings.
window.addEventListener("focus", () => refreshMeta());
async function refreshMeta() {
  if (!st) return;
  const [m, k] = await Promise.all([api.getMeta(), api.keyStatus()]);
  meta = m; key = k;
  render();
}

(async () => {
  [st, meta, key, paused] = await Promise.all([api.getSettings(), api.getMeta(), api.keyStatus(), api.isPaused()]);
  initTheme(st.theme);
  document.body.classList.add(`os-${meta.os}`);
  if (!st.onboarded && key.present) {
    st.onboarded = true;
    st = await api.saveSettings(st);
  }
  render();
})();
