// Convert keyboard events into Tauri global-shortcut accelerators
// ("Ctrl+Shift+Space") and pretty-print them per OS.

const MODS = ["Control", "Shift", "Alt", "Meta"];

/** Map KeyboardEvent.code to an accelerator key name, or null if unsupported. */
export function keyName(code: string): string | null {
  if (/^Key[A-Z]$/.test(code)) return code.slice(3);
  if (/^Digit[0-9]$/.test(code)) return code.slice(5);
  if (/^F([1-9]|1[0-9]|2[0-4])$/.test(code)) return code;
  const map: Record<string, string> = {
    Space: "Space", Enter: "Enter", Tab: "Tab", Backquote: "`", Minus: "-", Equal: "=",
    BracketLeft: "[", BracketRight: "]", Backslash: "\\", Semicolon: ";", Quote: "'",
    Comma: ",", Period: ".", Slash: "/", ArrowUp: "Up", ArrowDown: "Down",
    ArrowLeft: "Left", ArrowRight: "Right",
  };
  return map[code] ?? null;
}

export type Recorded = { accelerator: string } | { error: string } | null;

/** Returns an accelerator for a key event, an error, or null while only modifiers are held. */
export function fromEvent(e: Pick<KeyboardEvent, "code" | "key" | "ctrlKey" | "shiftKey" | "altKey" | "metaKey">): Recorded {
  if (MODS.includes(e.key)) return null;
  const key = keyName(e.code);
  if (!key) return { error: "That key can't be used in a shortcut." };
  const mods: string[] = [];
  if (e.ctrlKey) mods.push("Ctrl");
  if (e.altKey) mods.push("Alt");
  if (e.shiftKey) mods.push("Shift");
  if (e.metaKey) mods.push("Super");
  const isFn = /^F\d+$/.test(key);
  if (!mods.length && !isFn) return { error: "Add a modifier like Ctrl, Alt or ⌘." };
  if (mods.length === 1 && mods[0] === "Shift" && !isFn) return { error: "Shift alone would block typing; add Ctrl, Alt or ⌘." };
  return { accelerator: [...mods, key].join("+") };
}

export function pretty(acc: string, os: string): string[] {
  const mac = os === "macos";
  return acc.split("+").map((p) => {
    if (!mac) return p.replace("Super", "Win").replace("CommandOrControl", "Ctrl");
    return ({ Ctrl: "⌃", Control: "⌃", Alt: "⌥", Option: "⌥", Shift: "⇧", Super: "⌘", Cmd: "⌘", Command: "⌘", CommandOrControl: "⌘", Space: "Space" } as Record<string, string>)[p] ?? p;
  });
}
