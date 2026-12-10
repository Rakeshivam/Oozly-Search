import type { DatePreset } from "./types.ts";

export interface HighlightSegment {
  text: string;
  highlighted: boolean;
}

const QUERY_OPERATOR_WORDS = new Set(["and", "or", "not"]);

/**
 * Validates untrusted crawled URLs strictly against http:// and https:// schemes.
 * Returns null for javascript:, data:, vbscript:, relative links, or malformed URLs.
 */
export function sanitizeExternalHttpUrl(rawUrl?: string | null): string | null {
  if (!rawUrl) {
    return null;
  }
  const trimmed = rawUrl.trim();
  if (!trimmed) {
    return null;
  }
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
      return null;
    }
    if (!parsed.hostname) {
      return null;
    }
    return parsed.toString();
  } catch {
    return null;
  }
}

/**
 * Extracts a clean display domain/host from explicit domain or validated URL.
 */
export function extractDisplayHost(url?: string | null, domain?: string | null): string {
  if (domain && domain.trim().length > 0) {
    return domain.trim().toLowerCase();
  }
  const safe = sanitizeExternalHttpUrl(url);
  if (!safe) {
    return "indexed-document";
  }
  try {
    return new URL(safe).hostname.toLowerCase();
  } catch {
    return "indexed-document";
  }
}

/**
 * Extracts searchable terms from user query string (excluding boolean keywords and punctuation).
 */
export function extractHighlightTerms(rawQuery: string): string[] {
  if (!rawQuery || !rawQuery.trim()) {
    return [];
  }
  const tokens = rawQuery
    .replace(/["'()[\]{}:+-]/g, " ")
    .split(/\s+/)
    .map((t) => t.trim())
    .filter((t) => t.length >= 2 && !QUERY_OPERATOR_WORDS.has(t.toLowerCase()));

  const unique: string[] = [];
  const seen = new Set<string>();
  for (const token of tokens) {
    const lower = token.toLowerCase();
    if (!seen.has(lower)) {
      seen.add(lower);
      unique.push(token);
    }
  }
  // Longer terms first so overlapping terms highlight the fuller match
  unique.sort((a, b) => b.length - a.length);
  return unique.slice(0, 12);
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

/**
 * Splits plain text into safe JSX-renderable segments with boolean match flags.
 * Never outputs raw HTML strings or requires dangerouslySetInnerHTML.
 */
export function tokenizeHighlightSegments(text: string, rawQuery: string): HighlightSegment[] {
  if (!text) {
    return [];
  }
  const terms = extractHighlightTerms(rawQuery);
  if (terms.length === 0) {
    return [{ text, highlighted: false }];
  }

  const pattern = new RegExp(`(${terms.map(escapeRegExp).join("|")})`, "gi");
  const segments: HighlightSegment[] = [];
  let lastIndex = 0;

  for (const match of text.matchAll(pattern)) {
    const idx = match.index ?? 0;
    if (idx > lastIndex) {
      segments.push({ text: text.slice(lastIndex, idx), highlighted: false });
    }
    if (match[0].length > 0) {
      segments.push({ text: match[0], highlighted: true });
    }
    lastIndex = idx + match[0].length;
  }

  if (lastIndex < text.length) {
    segments.push({ text: text.slice(lastIndex), highlighted: false });
  }

  return segments.length > 0 ? segments : [{ text, highlighted: false }];
}

/**
 * Computes ISO-8601 UTC dateFrom/dateTo query params from UI date filter state.
 */
export function resolveDateRangeFromPreset(
  preset: DatePreset,
  customFrom?: string,
  customTo?: string,
  nowMs: number = Date.now()
): { dateFrom?: string; dateTo?: string } {
  const dayMs = 24 * 60 * 60 * 1000;
  if (preset === "any") {
    return {};
  }
  if (preset === "24h") {
    return { dateFrom: new Date(nowMs - dayMs).toISOString() };
  }
  if (preset === "7d") {
    return { dateFrom: new Date(nowMs - 7 * dayMs).toISOString() };
  }
  if (preset === "30d") {
    return { dateFrom: new Date(nowMs - 30 * dayMs).toISOString() };
  }
  if (preset === "1y") {
    return { dateFrom: new Date(nowMs - 365 * dayMs).toISOString() };
  }
  const result: { dateFrom?: string; dateTo?: string } = {};
  if (customFrom && customFrom.trim()) {
    const parsedFrom = new Date(`${customFrom.trim()}T00:00:00.000Z`);
    if (!Number.isNaN(parsedFrom.getTime())) {
      result.dateFrom = parsedFrom.toISOString();
    }
  }
  if (customTo && customTo.trim()) {
    const parsedTo = new Date(`${customTo.trim()}T23:59:59.999Z`);
    if (!Number.isNaN(parsedTo.getTime())) {
      result.dateTo = parsedTo.toISOString();
    }
  }
  return result;
}
