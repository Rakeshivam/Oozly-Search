import type {
  StudioRole,
  StudioSessionUser,
  StudioTelemetrySnapshot
} from "./types.ts";

export class StudioApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(message: string, status: number, code: string) {
    super(message);
    this.name = "StudioApiError";
    this.status = status;
    this.code = code;
  }
}

async function parseJsonOrThrow<T>(response: Response): Promise<T> {
  const payload = await response.json().catch(() => ({}));
  if (!response.ok) {
    const err = payload as { error?: string; message?: string };
    throw new StudioApiError(
      err.message || `Request failed (${response.status})`,
      response.status,
      err.error || "STUDIO_API_ERROR"
    );
  }
  return payload as T;
}

export async function loginStudio(
  username: string,
  password: string
): Promise<{ user: StudioSessionUser }> {
  const res = await fetch("/api/auth/login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ username, password })
  });
  return parseJsonOrThrow<{ user: StudioSessionUser }>(res);
}

export async function logoutStudio(): Promise<void> {
  await fetch("/api/auth/logout", { method: "POST" });
}

export async function fetchStudioOverview(): Promise<StudioTelemetrySnapshot> {
  const res = await fetch("/api/studio/overview", {
    method: "GET",
    cache: "no-store"
  });
  return parseJsonOrThrow<StudioTelemetrySnapshot>(res);
}

export async function ingestCrawlSeeds(
  urls: string[],
  priority: number
): Promise<{ accepted: number; duplicates: number; rejected: number }> {
  const res = await fetch("/api/studio/actions/seeds", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ urls, priority })
  });
  return parseJsonOrThrow<{ accepted: number; duplicates: number; rejected: number }>(res);
}

export async function triggerShardReconcile(
  shardId: number,
  reason: string
): Promise<{ reconcileRequested: boolean; shardId: number }> {
  const res = await fetch("/api/studio/actions/reconcile", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ shardId, reason })
  });
  return parseJsonOrThrow<{ reconcileRequested: boolean; shardId: number }>(res);
}

export async function flushIndexingShard(
  shardId: number
): Promise<{ flushed: boolean; segmentId: string }> {
  const res = await fetch("/api/studio/actions/flush", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ shardId })
  });
  return parseJsonOrThrow<{ flushed: boolean; segmentId: string }>(res);
}

export interface DiagnosticSearchResponse {
  queryId: string;
  query: string;
  totalHits: number;
  tookMillis: number;
  partial: boolean;
  expectedShards: number;
  respondedShards: number;
  failedShards: number[];
  hits: Array<{
    shardId: number;
    replicaId: string;
    docId: string;
    score: number;
    title: string;
    snippet: string;
    url?: string | null;
    domain?: string | null;
    explanation?: {
      docId?: string;
      totalScore?: number;
      profile?: string;
      summary?: string;
      components?: Array<{
        signal?: string;
        name?: string;
        score?: number;
        weight?: number;
        weightedContribution?: number;
        description?: string;
        details?: unknown;
      }>;
    } | null;
  }>;
}

export async function runDiagnosticSearch(
  query: string,
  profile: string,
  topK = 10
): Promise<DiagnosticSearchResponse> {
  const res = await fetch("/api/studio/diagnostics/search", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ query, profile, topK })
  });
  return parseJsonOrThrow<DiagnosticSearchResponse>(res);
}

export function canPerformOperatorActions(role: StudioRole): boolean {
  return role === "OPERATOR" || role === "ADMIN";
}
