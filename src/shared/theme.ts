import { listen } from "@tauri-apps/api/event";
import type { Settings } from "./ipc";

type Theme = Settings["theme"];
let current: Theme = "system";
const media = window.matchMedia("(prefers-color-scheme: dark)");

function apply() {
  const dark = current === "dark" || (current === "system" && media.matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
}

/** Apply the user's theme now and whenever it or the OS appearance changes. */
export function initTheme(theme: Theme) {
  current = theme;
  apply();
  media.addEventListener("change", apply);
  listen<Settings>("settings:changed", (e) => {
    current = e.payload.theme;
    apply();
  });
}

export function setTheme(theme: Theme) {
  current = theme;
  apply();
}
