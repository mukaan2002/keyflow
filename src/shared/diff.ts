import { diffWordsWithSpace } from "diff";

/** A run of text that is either unchanged or a single edit the user can toggle. */
export type Segment =
  | { kind: "same"; text: string }
  | { kind: "change"; id: number; removed: string; added: string; accepted: boolean };

/** Word-level diff grouped into toggleable changes. */
export function buildSegments(original: string, suggestion: string): Segment[] {
  const parts = diffWordsWithSpace(original, suggestion);
  const out: Segment[] = [];
  let id = 0;
  let pending: { removed: string; added: string } | null = null;
  const flush = () => {
    if (pending && (pending.removed || pending.added)) {
      out.push({ kind: "change", id: id++, ...pending, accepted: true });
    }
    pending = null;
  };
  for (const p of parts) {
    if (p.added || p.removed) {
      pending ??= { removed: "", added: "" };
      if (p.added) pending.added += p.value;
      else pending.removed += p.value;
    } else if (pending && /^\s+$/.test(p.value) && p.value.length <= 2) {
      // A lone space between two edits: fold it in so "a b" -> "c d" is one change.
      pending.removed += p.value;
      pending.added += p.value;
    } else {
      flush();
      out.push({ kind: "same", text: p.value });
    }
  }
  flush();
  return mergeSame(out);
}

function mergeSame(segs: Segment[]): Segment[] {
  const out: Segment[] = [];
  for (const s of segs) {
    const last = out[out.length - 1];
    if (s.kind === "same" && last?.kind === "same") last.text += s.text;
    else out.push(s);
  }
  return out;
}

/** The text that will be pasted, honouring which changes are accepted. */
export function resolve(segs: Segment[]): string {
  return segs.map((s) => (s.kind === "same" ? s.text : s.accepted ? s.added : s.removed)).join("");
}

export function changeCount(segs: Segment[]): number {
  return segs.filter((s) => s.kind === "change").length;
}

/** Share of the original that was rewritten (0..1); high values read better without strike-through. */
export function changeRatio(original: string, segs: Segment[]): number {
  const removed = segs.reduce((n, s) => n + (s.kind === "change" ? s.removed.length : 0), 0);
  return original.length ? removed / original.length : 1;
}
