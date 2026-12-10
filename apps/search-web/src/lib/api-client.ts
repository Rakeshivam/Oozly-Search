import {
  DEFAULT_SEARCH_SETTINGS,
  type DistributedSearchResponse,
  type SearchQueryParams,
  type SearchSettings,
  type SuggestResponse
} from "./types.ts";

const SETTINGS_STORAGE_KEY = "oozly_search_settings_v1";
const RECENT_QUERIES_KEY = "oozly_recent_queries_v1";

export class SearchApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(message: string, status: number, code: string) {
    super(message);
    this.name = "SearchApiError";
    this.status = status;
    this.code = code;
  }
}

export function buildSearchQueryString(params: SearchQueryParams): string {
  const qs = new URLSearchParams();
  qs.set("q", params.q);
  if (params.page && params.page > 1) {
    qs.set("page", String(params.page));
  } else {
    qs.set("page", "1");
  }
  if (params.pageSize) {
    qs.set("pageSize", String(params.pageSize));
  }
  if (params.domain?.trim()) {
    qs.set("domain", params.domain.trim());
  }
  if (params.dateFrom?.trim()) {
    qs.set("dateFrom", params.dateFrom.trim());
  }
  if (params.dateTo?.trim()) {
    qs.set("dateTo", params.dateTo.trim());
  }
  if (params.profile) {
    qs.set("profile", params.profile);
  }
  if (params.partialPolicy) {
    qs.set("partialPolicy", params.partialPolicy);
  }
  if (params.timeoutMs) {
    qs.set("timeoutMs", String(params.timeoutMs));
  }
  if (params.explain !== undefined) {
    qs.set("explain", String(params.explain));
  }
  return qs.toString();
}

export async function searchWeb(
  params: SearchQueryParams,
  signal?: AbortSignal
): Promise<DistributedSearchResponse> {
  const queryString = buildSearchQueryString(params);
  const headers: Record<string, string> = { Accept: "application/json" };
  if (params.queryId) {
    headers["X-Query-Id"] = params.queryId;
  }

  const response = await fetch(`/api/search?${queryString}`, {
    method: "GET",
    headers,
    signal,
    cache: "no-store"
  });

  if (!response.ok) {
    const payload = (await response.json().catch(() => ({}))) as {
      error?: string;
      message?: string;
    };
    throw new SearchApiError(
      payload.message || `Search request failed (${response.status})`,
      response.status,
      payload.error || "SEARCH_FAILED"
    );
  }

  return (await response.json()) as DistributedSearchResponse;
}

export async function fetchSuggestions(
  prefix: string,
  limit = 7,
  signal?: AbortSignal
): Promise<SuggestResponse> {
  const trimmed = prefix.trim();
  if (!trimmed) {
    return { query: "", suggestions: [], tookMillis: 0 };
  }
  const qs = new URLSearchParams({ q: trimmed, limit: String(limit) });
  const response = await fetch(`/api/suggest?${qs.toString()}`, {
    method: "GET",
    headers: { Accept: "application/json" },
    signal,
    cache: "no-store"
  });

  if (!response.ok) {
    return { query: trimmed, suggestions: [], tookMillis: 0, degraded: true };
  }
  return (await response.json()) as SuggestResponse;
}

export async function cancelSearch(queryId: string): Promise<{ queryId: string; cancelled: boolean }> {
  const response = await fetch(`/api/search/${encodeURIComponent(queryId)}`, {
    method: "DELETE",
    headers: { Accept: "application/json" }
  });
  if (!response.ok) {
    return { queryId, cancelled: false };
  }
  return (await response.json()) as { queryId: string; cancelled: boolean };
}

export function loadSearchSettings(): SearchSettings {
  if (typeof window === "undefined") {
    return DEFAULT_SEARCH_SETTINGS;
  }
  try {
    const raw = window.localStorage.getItem(SETTINGS_STORAGE_KEY);
    if (!raw) {
      return DEFAULT_SEARCH_SETTINGS;
    }
    const parsed = JSON.parse(raw) as Partial<SearchSettings>;
    return {
      profile: parsed.profile ?? DEFAULT_SEARCH_SETTINGS.profile,
      pageSize:
        typeof parsed.pageSize === "number" && parsed.pageSize >= 5 && parsed.pageSize <= 50
          ? parsed.pageSize
          : DEFAULT_SEARCH_SETTINGS.pageSize,
      partialPolicy: parsed.partialPolicy ?? DEFAULT_SEARCH_SETTINGS.partialPolicy,
      timeoutMs:
        typeof parsed.timeoutMs === "number" && parsed.timeoutMs >= 250 && parsed.timeoutMs <= 30000
          ? parsed.timeoutMs
          : DEFAULT_SEARCH_SETTINGS.timeoutMs,
      explain: typeof parsed.explain === "boolean" ? parsed.explain : DEFAULT_SEARCH_SETTINGS.explain,
      theme: parsed.theme ?? DEFAULT_SEARCH_SETTINGS.theme
    };
  } catch {
    return DEFAULT_SEARCH_SETTINGS;
  }
}

export function saveSearchSettings(settings: SearchSettings): void {
  if (typeof window === "undefined") {
    return;
  }
  try {
    window.localStorage.setItem(SETTINGS_STORAGE_KEY, JSON.stringify(settings));
  } catch {
    // Ignore storage quota errors
  }
}

export function loadRecentSearches(): string[] {
  if (typeof window === "undefined") {
    return [];
  }
  try {
    const raw = window.localStorage.getItem(RECENT_QUERIES_KEY);
    if (!raw) {
      return [];
    }
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed)
      ? parsed.filter((item): item is string => typeof item === "string" && item.trim().length > 0).slice(0, 8)
      : [];
  } catch {
    return [];
  }
}

export function recordRecentSearch(query: string): string[] {
  const clean = query.trim();
  if (!clean || typeof window === "undefined") {
    return [];
  }
  const existing = loadRecentSearches().filter((q) => q.toLowerCase() !== clean.toLowerCase());
  const next = [clean, ...existing].slice(0, 8);
  try {
    window.localStorage.setItem(RECENT_QUERIES_KEY, JSON.stringify(next));
  } catch {
    // Ignore storage quota errors
  }
  return next;
}

export function clearRecentSearches(): void {
  if (typeof window === "undefined") {
    return;
  }
  try {
    window.localStorage.removeItem(RECENT_QUERIES_KEY);
  } catch {
    // Ignore
  }
}
