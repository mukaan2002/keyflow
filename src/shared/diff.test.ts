import { describe, expect, it } from "vitest";
import { buildSegments, changeCount, resolve } from "./diff";

describe("diff segments", () => {
  it("accepting everything yields the suggestion", () => {
    const o = "i has a apple and  two banana.";
    const s = "I have an apple and two bananas.";
    const segs = buildSegments(o, s);
    expect(resolve(segs)).toBe(s);
    expect(changeCount(segs)).toBeGreaterThan(0);
  });

  it("rejecting everything yields the original", () => {
    const o = "Teh quick brown fox jump over the lazy dog";
    const s = "The quick brown fox jumps over the lazy dog.";
    const segs = buildSegments(o, s).map((x) => (x.kind === "change" ? { ...x, accepted: false } : x));
    expect(resolve(segs)).toBe(o);
  });

  it("individual toggles mix both", () => {
    const o = "Teh cat sat on teh mat";
    const s = "The cat sat on the mat";
    const segs = buildSegments(o, s);
    const first = segs.find((x) => x.kind === "change")!;
    if (first.kind === "change") first.accepted = false;
    expect(resolve(segs)).toBe("Teh cat sat on the mat");
  });

  it("identical text has no changes", () => {
    expect(changeCount(buildSegments("All good.", "All good."))).toBe(0);
  });

  it("handles multilingual text", () => {
    const o = "Dzien dobry, jak sie masz?";
    const s = "Dzień dobry, jak się masz?";
    expect(resolve(buildSegments(o, s))).toBe(s);
  });
});
