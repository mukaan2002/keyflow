import { describe, expect, it } from "vitest";
import { fromEvent, pretty } from "./shortcut";

const ev = (code: string, key: string, m: Partial<Record<"ctrlKey" | "shiftKey" | "altKey" | "metaKey", boolean>> = {}) =>
  ({ code, key, ctrlKey: false, shiftKey: false, altKey: false, metaKey: false, ...m });

describe("shortcut recorder", () => {
  it("records modifier combos", () => {
    expect(fromEvent(ev("Space", " ", { ctrlKey: true, shiftKey: true }))).toEqual({ accelerator: "Ctrl+Shift+Space" });
    expect(fromEvent(ev("KeyK", "k", { metaKey: true, altKey: true }))).toEqual({ accelerator: "Alt+Super+K" });
  });
  it("waits while only modifiers are down", () => {
    expect(fromEvent(ev("ShiftLeft", "Shift", { shiftKey: true }))).toBeNull();
  });
  it("rejects bare keys and shift-only", () => {
    expect(fromEvent(ev("KeyA", "a"))).toHaveProperty("error");
    expect(fromEvent(ev("KeyA", "A", { shiftKey: true }))).toHaveProperty("error");
    expect(fromEvent(ev("F8", "F8"))).toEqual({ accelerator: "F8" });
  });
  it("pretty prints for macOS and Windows", () => {
    expect(pretty("Ctrl+Shift+Space", "macos")).toEqual(["⌃", "⇧", "Space"]);
    expect(pretty("Alt+Super+K", "windows")).toEqual(["Alt", "Win", "K"]);
  });
});
