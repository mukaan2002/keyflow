// Typed wrappers around the Rust commands in src-tauri/src/lib.rs.
import { invoke, Channel } from "@tauri-apps/api/core";

export type Mode =
  | "fix" | "improve" | "professional" | "casual" | "academic"
  | "shorten" | "expand" | "translate" | "native";

export interface AppStyle { app: string; style: string }

export interface Settings {
  shortcut: string;
  default_style: "auto" | "professional" | "casual" | "academic";
  auto_mode: "fix" | "improve" | "none";
  translate_target: string;
  preferred_language: string;
  theme: "system" | "light" | "dark";
  launch_at_login: boolean;
  dictionary: string[];
  app_styles: AppStyle[];
  ai: { provider: "anthropic" | "ollama"; model: string; ollama_url: string; ollama_model: string };
  privacy: { skip_secure_fields: boolean; excluded_apps: string[]; collect_stats: boolean; share_app_context: boolean };
  onboarded: boolean;
}

export interface SessionInfo {
  id: number;
  text: string;
  words: number;
  app_name: string;
  context: { label: string; description: string } | null;
  language: { name: string; code: string; confident: boolean } | null;
  auto_mode: string;
  translate_target: string;
}

export type ToolbarPayload =
  | ({ kind: "session" } & SessionInfo)
  | { kind: "notice"; title: string; detail: string };

export type StreamEvent = { type: "delta"; text: string } | { type: "reset" };

export interface KeyStatus { present: boolean; source: "keychain" | "environment" | "none"; hint: string | null }
export interface Meta { version: string; os: string; models: [string, string][]; accessibility: boolean; default_shortcut: string }
export interface Stats {
  runs: Record<string, number>;
  replacements: number;
  words_improved: number;
  daily: Record<string, number>;
  apps: Record<string, number>;
}

export const api = {
  currentSession: () => invoke<SessionInfo | null>("current_session"),
  runMode: (mode: Mode, onEvent: (e: StreamEvent) => void, alternativeTo?: string) => {
    const ch = new Channel<StreamEvent>();
    ch.onmessage = onEvent;
    return invoke<string>("run_mode", { mode, alternativeTo: alternativeTo ?? null, onEvent: ch });
  },
  applyReplacement: (text: string) => invoke<void>("apply_replacement", { text }),
  copyResult: (text: string) => invoke<void>("copy_result", { text }),
  dismiss: (restoreFocus = true) => invoke<void>("dismiss", { restoreFocus }),
  fitToolbar: (width: number, height: number) => invoke<void>("fit_toolbar", { width, height }),
  openSettings: (page?: string) => invoke<void>("open_settings", { page: page ?? null }),
  getMeta: () => invoke<Meta>("get_meta"),
  getSettings: () => invoke<Settings>("get_settings"),
  saveSettings: (settings: Settings) => invoke<Settings>("save_settings", { settings }),
  keyStatus: () => invoke<KeyStatus>("key_status"),
  setApiKey: (key: string | null) => invoke<KeyStatus>("set_api_key", { key }),
  testAi: () => invoke<string>("test_ai"),
  getStats: () => invoke<Stats>("get_stats"),
  resetStats: () => invoke<Stats>("reset_stats"),
  requestAccessibility: () => invoke<boolean>("request_accessibility"),
  setPaused: (paused: boolean) => invoke<boolean>("set_paused", { paused }),
  isPaused: () => invoke<boolean>("is_paused"),
};

export const LANGUAGES = [
  "English", "Polish", "Turkish", "German", "French", "Spanish", "Italian", "Portuguese",
  "Dutch", "Swedish", "Ukrainian", "Russian", "Czech", "Greek", "Arabic", "Hebrew",
  "Hindi", "Japanese", "Korean", "Chinese (Simplified)", "Chinese (Traditional)",
];
