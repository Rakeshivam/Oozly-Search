"use client";

import React, { useState } from "react";
import { Activity, AlertCircle, BarChart3, Play, SearchX, Sparkles } from "lucide-react";
import {
  type DiagnosticSearchResponse,
  runDiagnosticSearch,
  StudioApiError
} from "@/lib/studio-client";
import type { QueryAnalyticsResponse, TelemetryHistoryPoint } from "@/lib/types";
import { AreaTelemetryChart, HorizontalBarChart } from "../TelemetryCharts";
import { SubsystemOfflineBanner } from "./CrawlerModules";

interface SearchAnalyticsModuleProps {
  analytics: QueryAnalyticsResponse | null;
  history: TelemetryHistoryPoint[];
  errorMessage?: string;
  onRefresh: () => void;
  onOpenRankingDiag?: (query: string) => void;
}

export function SearchAnalyticsModule({
  analytics,
  errorMessage,
  onRefresh
}: SearchAnalyticsModuleProps) {
  const profileBars = Object.entries(analytics?.profileCounts ?? {}).map(([profile, count]) => ({
    label: profile,
    value: count,
    color: "var(--studio-accent)"
  }));

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-4 sm:grid-cols-3">
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Total Executed Searches
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {(analytics?.totalQueries ?? 0).toLocaleString()}
          </p>
        </div>
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Zero-Result Rate
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {((analytics?.zeroResultRate ?? 0) * 100).toFixed(1)}%
          </p>
        </div>
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Mean Query Latency
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {(analytics?.latency.avgMs ?? 0).toFixed(1)} ms
          </p>
        </div>
      </div>

      <HorizontalBarChart
        title="Query Traffic by Ranking Profile"
        subtitle="Real-time distribution across TF_IDF, BM25, BM25F, and FULL_COMPOSITE"
        items={profileBars}
        emptyMessage="Execute searches in Search Web or Ranking Diagnostics to record traffic."
      />

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Recent Search Execution Log</h2>
        </div>

        {!analytics || analytics.recentQueries.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No recent queries recorded by Query Coordinator yet.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
                <tr>
                  <th className="px-4 py-2.5 font-medium">Query</th>
                  <th className="px-4 py-2.5 font-medium">Profile</th>
                  <th className="px-4 py-2.5 font-medium">Total Hits</th>
                  <th className="px-4 py-2.5 font-medium">Latency</th>
                  <th className="px-4 py-2.5 font-medium">Executed At</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
                {analytics.recentQueries.map((q) => (
                  <tr key={q.queryId}>
                    <td className="px-4 py-3 font-medium">{q.query}</td>
                    <td className="px-4 py-3 font-mono-telemetry">{q.profile}</td>
                    <td
                      className="px-4 py-3 font-mono-telemetry"
                      style={{ color: q.totalHits === 0 ? "var(--studio-amber)" : "var(--studio-emerald)" }}
                    >
                      {q.totalHits.toLocaleString()}
                    </td>
                    <td className="px-4 py-3 font-mono-telemetry">
                      {q.tookMillis} ms{q.partial ? " (partial)" : ""}
                    </td>
                    <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                      {new Date(q.executedAt).toLocaleTimeString()}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}

export function QueryLatencyModule({
  analytics,
  history,
  errorMessage,
  onRefresh
}: SearchAnalyticsModuleProps) {
  const lat = analytics?.latency;
  const labels = history.map((h) => h.label);

  const percentileBars = lat
    ? [
        { label: "P50 Median", value: lat.p50Ms, displayValue: `${lat.p50Ms.toFixed(1)} ms`, color: "#10b981" },
        { label: "Mean Avg", value: lat.avgMs, displayValue: `${lat.avgMs.toFixed(1)} ms`, color: "#38bdf8" },
        { label: "P95 Tail", value: lat.p95Ms, displayValue: `${lat.p95Ms.toFixed(1)} ms`, color: "#f59e0b" },
        { label: "P99 Tail", value: lat.p99Ms, displayValue: `${lat.p99Ms.toFixed(1)} ms`, color: "#ef4444" },
        { label: "Max Peak", value: lat.maxMs, displayValue: `${lat.maxMs.toFixed(1)} ms`, color: "#a78bfa" }
      ]
    : [];

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-4 sm:grid-cols-4">
        {[
          { label: "P50 Latency", value: `${(lat?.p50Ms ?? 0).toFixed(1)} ms` },
          { label: "P95 Latency", value: `${(lat?.p95Ms ?? 0).toFixed(1)} ms` },
          { label: "P99 Latency", value: `${(lat?.p99Ms ?? 0).toFixed(1)} ms` },
          { label: "Sample Window", value: `${lat?.sampleCount ?? 0} queries` }
        ].map((card) => (
          <div
            key={card.label}
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
          >
            <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
              <span>{card.label}</span>
              <Activity className="h-3.5 w-3.5" style={{ color: "var(--studio-accent)" }} />
            </div>
            <p className="mt-2 font-mono-telemetry text-xl font-semibold tabular-nums-metric">
              {card.value}
            </p>
          </div>
        ))}
      </div>

      <AreaTelemetryChart
        title="Rolling Query Latency Quantiles (SSE Stream)"
        subtitle="Two-phase scatter-gather + global top-K merge response time in milliseconds"
        labels={labels}
        unit=" ms"
        series={[
          { key: "p99", label: "P99", color: "#ef4444", values: history.map((h) => h.p99Ms) },
          { key: "p95", label: "P95", color: "#f59e0b", values: history.map((h) => h.p95Ms) },
          { key: "p50", label: "P50", color: "#10b981", values: history.map((h) => h.p50Ms) }
        ]}
      />

      <HorizontalBarChart
        title="Latency Distribution Benchmarks"
        subtitle="Calculated across bounded ring of up to 2,000 coordinator executions"
        items={percentileBars}
        emptyMessage="No query latency samples collected yet."
      />
    </div>
  );
}

export function ZeroResultSearchesModule({
  analytics,
  errorMessage,
  onRefresh,
  onOpenRankingDiag
}: SearchAnalyticsModuleProps) {
  const zeroQueries = analytics?.topZeroResultQueries ?? [];

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-4 sm:grid-cols-2">
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Zero-Result Search Count
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric" style={{ color: "var(--studio-amber)" }}>
            {(analytics?.zeroResultQueries ?? 0).toLocaleString()}
          </p>
        </div>
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Zero-Result Share of Total Traffic
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {((analytics?.zeroResultRate ?? 0) * 100).toFixed(2)}%
          </p>
        </div>
      </div>

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="flex items-center gap-2 border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <SearchX className="h-4 w-4" style={{ color: "var(--studio-amber)" }} />
          <h2 className="text-sm font-semibold">Unmatched & Coverage-Gap Queries</h2>
        </div>

        {zeroQueries.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No zero-result searches recorded. Gaps appear automatically when queries return 0 hits.
          </div>
        ) : (
          <table className="w-full text-left text-xs">
            <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
              <tr>
                <th className="px-4 py-2.5 font-medium">Query String</th>
                <th className="px-4 py-2.5 font-medium">Frequency</th>
                <th className="px-4 py-2.5 font-medium">Last Profile</th>
                <th className="px-4 py-2.5 font-medium">Last Seen</th>
                <th className="px-4 py-2.5 font-medium">Action</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
              {zeroQueries.map((zq) => (
                <tr key={zq.query}>
                  <td className="px-4 py-3 font-medium">{zq.query}</td>
                  <td className="px-4 py-3 font-mono-telemetry">{zq.count}</td>
                  <td className="px-4 py-3 font-mono-telemetry">{zq.profile}</td>
                  <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                    {new Date(zq.lastSeenAt).toLocaleString()}
                  </td>
                  <td className="px-4 py-3">
                    {onOpenRankingDiag && (
                      <button
                        type="button"
                        onClick={() => onOpenRankingDiag(zq.query)}
                        className="rounded-lg border px-2.5 py-1 text-[11px] font-medium"
                        style={{ borderColor: "var(--studio-border-strong)", color: "var(--studio-accent)" }}
                      >
                        Diagnose
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
}

export function RankingDiagnosticsModule({ initialQuery = "distributed search" }: { initialQuery?: string }) {
  const [query, setQuery] = useState(initialQuery);
  const [profile, setProfile] = useState("FULL_COMPOSITE");
  const [running, setRunning] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<DiagnosticSearchResponse | null>(null);

  const execute = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!query.trim()) return;
    setRunning(true);
    setError(null);
    try {
      const res = await runDiagnosticSearch(query.trim(), profile, 10);
      setResult(res);
    } catch (err) {
      setError(err instanceof StudioApiError ? err.message : "Ranking diagnostic request failed.");
    } finally {
      setRunning(false);
    }
  };

  return (
    <div className="space-y-5">
      <div
        className="rounded-2xl border p-5"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="mb-3 flex items-center gap-2">
          <Sparkles className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
          <h2 className="text-sm font-semibold">Live Ranking Profile & SearchExplanation Lab</h2>
        </div>

        <form onSubmit={execute} className="grid gap-3 md:grid-cols-[1fr_240px_auto]">
          <input
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Query expression (supports phrases & boolean operators)..."
            className="rounded-xl border px-3.5 py-2 text-xs outline-none"
            style={{
              backgroundColor: "var(--studio-elevated)",
              borderColor: "var(--studio-border-strong)"
            }}
          />
          <select
            value={profile}
            onChange={(e) => setProfile(e.target.value)}
            className="rounded-xl border px-3 py-2 text-xs outline-none"
            style={{
              backgroundColor: "var(--studio-elevated)",
              borderColor: "var(--studio-border-strong)"
            }}
          >
            <option value="FULL_COMPOSITE">FULL_COMPOSITE</option>
            <option value="BM25F_PHRASE_PROXIMITY">BM25F_PHRASE_PROXIMITY</option>
            <option value="BM25F">BM25F</option>
            <option value="BM25">BM25</option>
            <option value="TF_IDF">TF_IDF</option>
          </select>
          <button
            type="submit"
            disabled={running}
            className="inline-flex items-center justify-center gap-1.5 rounded-xl px-4 py-2 text-xs font-semibold text-white disabled:opacity-50"
            style={{ backgroundColor: "var(--studio-accent-strong)" }}
          >
            <Play className="h-3.5 w-3.5" />
            {running ? "Executing…" : "Explain Query"}
          </button>
        </form>
      </div>

      {error && (
        <div
          className="flex items-start gap-2 rounded-2xl border p-4 text-xs"
          style={{
            backgroundColor: "rgba(239, 68, 68, 0.1)",
            borderColor: "rgba(239, 68, 68, 0.35)",
            color: "#fca5a5"
          }}
        >
          <AlertCircle className="h-4 w-4 shrink-0 mt-0.5" />
          <span>{error}</span>
        </div>
      )}

      {result && (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-3 text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            <span>
              Total Hits: <strong className="text-slate-100">{result.totalHits}</strong>
            </span>
            <span className="font-mono-telemetry">Took {result.tookMillis} ms</span>
            <span className="font-mono-telemetry">
              Shards: {result.respondedShards}/{result.expectedShards}
            </span>
          </div>

          {result.hits.length === 0 ? (
            <div
              className="rounded-2xl border p-8 text-center text-xs"
              style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)", color: "var(--studio-ink-muted)" }}
            >
              Query matched 0 documents across responsive shards.
            </div>
          ) : (
            <div className="space-y-4">
              {result.hits.map((hit, idx) => {
                const comps = hit.explanation?.components ?? [];
                const barItems = comps.map((c, i) => ({
                  label: `${c.signal ?? c.name ?? `Signal ${i + 1}`} (${
                    c.description ?? (typeof c.details === "string" ? c.details : `score=${Number(c.score ?? 0).toFixed(3)}`)
                  })`,
                  value: Number(c.weightedContribution ?? c.score ?? 0),
                  displayValue: `+${Number(c.weightedContribution ?? c.score ?? 0).toFixed(4)}`,
                  color: i % 2 === 0 ? "#38bdf8" : "#10b981"
                }));

                return (
                  <div
                    key={`${hit.shardId}-${hit.docId}`}
                    className="rounded-2xl border p-4 space-y-3"
                    style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <span
                          className="inline-flex h-6 w-6 items-center justify-center rounded-lg font-mono-telemetry text-xs font-semibold"
                          style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-accent)" }}
                        >
                          #{idx + 1}
                        </span>
                        <div>
                          <h3 className="text-sm font-semibold">{hit.title || hit.docId}</h3>
                          <p className="font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                            doc={hit.docId} · shard={hit.shardId} · replica={hit.replicaId}
                          </p>
                        </div>
                      </div>
                      <span className="inline-flex items-center gap-1 rounded-xl bg-slate-800 px-3 py-1 font-mono-telemetry text-xs font-semibold">
                        <BarChart3 className="h-3.5 w-3.5" style={{ color: "var(--studio-emerald)" }} />
                        {hit.score.toFixed(4)}
                      </span>
                    </div>

                    {barItems.length > 0 ? (
                      <HorizontalBarChart
                        title="Weighted Signal Contributions"
                        items={barItems}
                      />
                    ) : hit.explanation ? (
                      <pre className="font-mono-telemetry overflow-x-auto rounded-xl bg-slate-950/60 p-3 text-[11px] text-slate-300">
                        {JSON.stringify(hit.explanation, null, 2)}
                      </pre>
                    ) : (
                      <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                        No SearchExplanation payload returned for this hit.
                      </p>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
