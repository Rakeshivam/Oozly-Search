"use client";

import React, { useState } from "react";
import { AlertCircle } from "lucide-react";
import {
  type DiagnosticSearchResponse,
  runDiagnosticSearch,
  StudioApiError
} from "@/lib/studio-client";
import type { QueryAnalyticsResponse, TelemetryHistoryPoint } from "@/lib/types";
import { AreaTelemetryChart } from "../TelemetryCharts";
import { SubsystemOfflineBanner } from "./CrawlerModules";
import {
  DistributionCard,
  FigmaIcon,
  MetricCard,
  StudioTableCard,
  StudioTableHeading
} from "../StudioPrimitives";

interface SearchAnalyticsModuleProps {
  analytics: QueryAnalyticsResponse | null;
  history: TelemetryHistoryPoint[];
  errorMessage?: string;
  onRefresh: () => void;
  onOpenRankingDiag?: (query: string) => void;
}

export function SearchAnalyticsModule({
  analytics,
  history,
  errorMessage,
  onRefresh,
  onOpenRankingDiag
}: SearchAnalyticsModuleProps) {
  const uniqueRecentQueries = new Set(analytics?.recentQueries.map((query) => query.query) ?? []).size;
  const profileEntries = Object.entries(analytics?.profileCounts ?? {});
  const totalProfileCount = profileEntries.reduce((sum, [, count]) => sum + count, 0);
  const recentQueries = analytics?.recentQueries ?? [];

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Total searches"
          value={(analytics?.totalQueries ?? 0).toLocaleString()}
          detail="recorded queries"
          icon="imgKpiIconTotalSearches"
          tone="blue"
        />
        <MetricCard
          label="Unique queries"
          value={uniqueRecentQueries.toLocaleString()}
          detail={`${recentQueries.length} recent samples`}
          icon="imgKpiIconUniqueQueries"
          tone="green"
        />
        <MetricCard
          label="Zero results"
          value={`${((analytics?.zeroResultRate ?? 0) * 100).toFixed(1)}%`}
          detail={`${(analytics?.zeroResultQueries ?? 0).toLocaleString()} unmatched`}
          icon="imgKpiIconZeroResultRate"
          tone="green"
        />
        <MetricCard
          label="Avg latency"
          value={`${(analytics?.latency.avgMs ?? 0).toFixed(1)} ms`}
          detail={`${analytics?.latency.sampleCount ?? 0} measured`}
          icon="imgKpiIconAvgPerDay"
          tone="blue"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Search volume"
          subtitle="Recent telemetry"
          labels={history.map((point) => point.label)}
          series={[
            {
              key: "search-volume",
              label: "Search volume",
              color: "#1a73e8",
              values: history.map((point) => point.totalQueries)
            }
          ]}
          emptyMessage="No search volume samples are available yet."
        />
        <DistributionCard
          title="Profile mix"
          subtitle="Current distribution"
          rows={profileEntries.map(([profile, count]) => ({
            label: profile,
            value:
              totalProfileCount > 0
                ? `${Math.round((count / totalProfileCount) * 100)}% (${count})`
                : String(count)
          }))}
          emptyMessage="No ranking profile distribution is available yet."
        />
      </div>

      <section
        className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div>
          <h2 className="text-[13px] font-semibold leading-none text-[#0f172a]">
            Search profile mix
          </h2>
          <p className="mt-1.5 text-[10px] leading-none text-[#475569]">Query share · recorded total</p>
        </div>
        {profileEntries.length === 0 ? (
          <p className="py-2 text-[10px] text-[var(--studio-ink-muted)]">
            No ranking profile share data recorded yet.
          </p>
        ) : (
          <div className="space-y-2">
            {profileEntries.map(([profile, count]) => {
              const pct =
                totalProfileCount > 0 ? Math.round((count / totalProfileCount) * 100) : 0;
              return (
                <div
                  key={profile}
                  className="grid grid-cols-[minmax(110px,1fr)_minmax(90px,110px)_48px] items-center gap-[6px]"
                >
                  <span className="truncate text-[10px] text-[#475569]">{profile}</span>
                  <div className="h-[5px] overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                    <div
                      className="h-full rounded-[3px] bg-[#1a73e8]"
                      style={{ width: `${Math.max(4, pct)}%` }}
                    />
                  </div>
                  <span className="font-mono-telemetry text-[9px] font-medium text-[#0f172a] tabular-nums-metric">
                    {pct}%
                  </span>
                </div>
              );
            })}
          </div>
        )}
      </section>

      <StudioTableCard
        title="Recent query and event log"
        empty={!analytics || recentQueries.length === 0}
        emptyMessage="No recent queries recorded by Query Coordinator yet."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconTime">TIME</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconEvent">QUERY</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconActor">PROFILE</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconResult">HITS / LATENCY</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {recentQueries.map((q) => (
              <tr
                key={q.queryId}
                onClick={() => onOpenRankingDiag?.(q.query)}
                className={onOpenRankingDiag ? "cursor-pointer transition-colors hover:bg-[#f8fafc]" : ""}
                title={onOpenRankingDiag ? "Inspect query in Ranking Diagnostics" : undefined}
              >
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  {new Date(q.executedAt).toLocaleTimeString([], { hour12: false })}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#1a73e8] hover:underline">
                  {q.query}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{q.profile}</td>
                <td
                  className="px-2.5 py-[6px] pr-0 font-mono-telemetry"
                  style={{ color: q.totalHits === 0 ? "var(--studio-amber)" : "#475569" }}
                >
                  {q.totalHits.toLocaleString()} hits · {q.tookMillis} ms{q.partial ? " (partial)" : ""}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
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
  const recentQueries = analytics?.recentQueries ?? [];

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="P50"
          value={`${(lat?.p50Ms ?? 0).toFixed(1)} ms`}
          detail="median latency"
          icon="imgKpiIconP50"
          tone="green"
        />
        <MetricCard
          label="P95"
          value={`${(lat?.p95Ms ?? 0).toFixed(1)} ms`}
          detail="95th percentile"
          icon="imgKpiIconP50"
          tone="green"
        />
        <MetricCard
          label="P99"
          value={`${(lat?.p99Ms ?? 0).toFixed(1)} ms`}
          detail="99th percentile"
          icon="imgKpiIconP50"
          tone="green"
        />
        <MetricCard
          label="Max"
          value={`${(lat?.maxMs ?? 0).toFixed(0)} ms`}
          detail={`${lat?.sampleCount ?? 0} samples`}
          icon="imgKpiIconMax"
          tone="amber"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Latency percentiles"
          subtitle="Rolling P50 / P95 response time"
          labels={labels}
          unit=" ms"
          series={[
            { key: "p50", label: "P50", color: "#1a73e8", values: history.map((h) => h.p50Ms) },
            { key: "p95", label: "P95", color: "#059669", values: history.map((h) => h.p95Ms) }
          ]}
        />
        <DistributionCard
          title="Latency by profile"
          subtitle="Current distribution"
          rows={[
            { label: "Mean Avg", value: `${(lat?.avgMs ?? 0).toFixed(1)} ms` },
            { label: "P95 Tail", value: `${(lat?.p95Ms ?? 0).toFixed(1)} ms` },
            { label: "Samples", value: `${lat?.sampleCount ?? 0}` }
          ]}
        />
      </div>

      <StudioTableCard
        title="Recent query and event log"
        empty={recentQueries.length === 0}
        emptyMessage="No query latency samples collected yet."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconTime">TIME</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconEvent">QUERY</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconActor">PROFILE</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconResult">LATENCY</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {recentQueries.slice(0, 6).map((q) => (
              <tr key={q.queryId}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  {new Date(q.executedAt).toLocaleTimeString([], { hour12: false })}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{q.query}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{q.profile}</td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {q.tookMillis} ms
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function ZeroResultSearchesModule({
  analytics,
  history,
  errorMessage,
  onRefresh,
  onOpenRankingDiag
}: SearchAnalyticsModuleProps) {
  const zeroQueries = analytics?.topZeroResultQueries ?? [];
  const maxQueryCount = Math.max(1, ...zeroQueries.map((query) => query.count));
  const lastDayTimestamp = Date.now() - 24 * 60 * 60 * 1000;
  const zeroResultHistory = history.filter(
    (point) =>
      point.zeroResultQueries !== null &&
      Date.parse(point.timestamp) >= lastDayTimestamp
  );

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Query Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Zero-result rate"
          value={analytics ? `${(analytics.zeroResultRate * 100).toFixed(1)}%` : "—"}
          detail="current analytics window"
          icon="imgKpiIconZeroResultRate"
          tone="amber"
        />
        <MetricCard
          label="Queries affected"
          value={analytics?.zeroResultQueries.toLocaleString() ?? "—"}
          detail="unique queries"
          icon="imgKpiIconZeroResultRate"
          tone="blue"
        />
        <MetricCard
          label="Recoverable gaps"
          value={zeroQueries.length.toLocaleString()}
          detail="tracked patterns"
          icon="imgKpiIconRecoverableGaps"
          tone="green"
        />
        <MetricCard
          label="Change"
          value="—"
          detail="prior-period unavailable"
          icon="imgKpiIconChange"
          tone="green"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Zero-result trend"
          subtitle="Last 24 hours"
          labels={zeroResultHistory.map((point) => point.label)}
          series={[
            {
              key: "zero-results",
              label: "Zero-result trend",
              color: "#1a73e8",
              values: zeroResultHistory.map((point) => point.zeroResultQueries ?? 0)
            }
          ]}
          emptyMessage="No zero-result trend samples are available yet."
        />
        <section className="studio-panel flex min-h-[211px] min-w-0 flex-col gap-[9px] overflow-hidden rounded-[9px] p-[14px]">
          <div>
            <h2 className="text-[13px] font-semibold leading-none text-[#0f172a]">Top query gaps</h2>
            <p className="mt-1.5 text-[10px] leading-none text-[var(--studio-ink-secondary)]">
              Current distribution
            </p>
          </div>
          {zeroQueries.length === 0 ? (
            <p className="py-2 text-[10px] text-[var(--studio-ink-muted)]">
              No top query gaps are available yet.
            </p>
          ) : (
            zeroQueries.slice(0, 3).map((query) => (
              <div
                key={query.query}
                className="grid h-[22px] grid-cols-[minmax(0,1fr)_88px_auto] items-center gap-[8px]"
              >
                <span className="min-w-0 truncate text-[9px] text-[var(--studio-ink-secondary)]" title={query.query}>
                  {query.query}
                </span>
                <span className="h-[5px] w-full overflow-hidden rounded-[3px] bg-slate-100">
                  <span
                    className="block h-full rounded-[3px] bg-[var(--studio-amber)]"
                    style={{ width: `${Math.min(100, (query.count / maxQueryCount) * 100)}%` }}
                  />
                </span>
                {onOpenRankingDiag && (
                  <button
                    type="button"
                    onClick={() => onOpenRankingDiag(query.query)}
                    className="inline-flex h-[22px] shrink-0 items-center gap-1 whitespace-nowrap rounded-[10px] bg-[#eff6ff] px-[7px] py-[4px] text-[9px] font-semibold leading-none text-[var(--studio-accent)]"
                  >
                    <FigmaIcon name="imgDiagnoseIcon" size={12} />
                    Diagnose
                  </button>
                )}
              </div>
            ))
          )}
          <img
            src="/studio-assets/imgLightSearchGapIllustration.svg"
            alt=""
            aria-hidden="true"
            width={54}
            height={42}
            className="mt-auto"
            draggable={false}
          />
        </section>
      </div>

      <StudioTableCard
        title="Query opportunity log"
        empty={zeroQueries.length === 0}
        emptyMessage="No zero-result searches are recorded yet."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconTime">QUERY</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconEvent">FREQUENCY</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconActor">PROFILE</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconResult">LAST SEEN</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {zeroQueries.map((zq) => (
              <tr key={zq.query}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  <div className="flex items-center gap-2">
                    <span>{zq.query}</span>
                    {onOpenRankingDiag && (
                      <button
                        type="button"
                        onClick={() => onOpenRankingDiag(zq.query)}
                        className="inline-flex items-center gap-1 rounded-[10px] bg-[#eff6ff] px-1.5 py-0.5 text-[8px] font-semibold text-[#1a73e8]"
                      >
                        Diagnose
                      </button>
                    )}
                  </div>
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{zq.count}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{zq.profile}</td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {new Date(zq.lastSeenAt).toLocaleTimeString([], { hour12: false })}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function RankingDiagnosticsModule({
  initialQuery = "distributed search",
  analytics = null
}: {
  initialQuery?: string;
  analytics?: QueryAnalyticsResponse | null;
}) {
  const [query, setQuery] = useState(initialQuery);
  const [profile, setProfile] = useState("FULL_COMPOSITE");
  const [compareProfile, setCompareProfile] = useState<string>("BM25F");
  const [running, setRunning] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<DiagnosticSearchResponse | null>(null);
  const [baselineResult, setBaselineResult] = useState<DiagnosticSearchResponse | null>(null);
  const [selectedHitIdx, setSelectedHitIdx] = useState(0);

  const effectiveCompare = compareProfile && compareProfile !== profile ? compareProfile : null;

  const execute = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!query.trim()) return;
    setRunning(true);
    setError(null);
    setSelectedHitIdx(0);
    try {
      if (effectiveCompare) {
        const [primaryRes, altRes] = await Promise.all([
          runDiagnosticSearch(query.trim(), profile, 10),
          runDiagnosticSearch(query.trim(), effectiveCompare, 10)
        ]);
        setResult(primaryRes);
        setBaselineResult(altRes);
      } else {
        const res = await runDiagnosticSearch(query.trim(), profile, 10);
        setResult(res);
        setBaselineResult(null);
      }
    } catch (err) {
      setError(err instanceof StudioApiError ? err.message : "Ranking diagnostic request failed.");
    } finally {
      setRunning(false);
    }
  };

  const activeHit = result?.hits[selectedHitIdx] ?? result?.hits[0] ?? null;
  const comps = activeHit?.explanation?.components ?? [];
  const maxContrib = Math.max(
    0.0001,
    ...comps.map((c) => Math.abs(Number(c.weightedContribution ?? c.score ?? 0)))
  );
  const alternativeProfile = effectiveCompare ?? (profile === "FULL_COMPOSITE" ? "BM25F" : "FULL_COMPOSITE");
  const latestMs = result
    ? `${result.tookMillis} ms`
    : analytics
      ? `${analytics.latency.p95Ms.toFixed(1)} ms`
      : "—";

  const baselineRankByDoc = new Map<string, { rank: number; score: number }>();
  (baselineResult?.hits ?? []).forEach((h, idx) => {
    baselineRankByDoc.set(`${h.shardId}:${h.docId}`, { rank: idx + 1, score: h.score });
  });

  return (
    <div className="space-y-[14px]">
      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Primary profile"
          value={profile}
          detail="active test"
          icon="imgKpiIconActiveProfile"
          tone="blue"
        />
        <MetricCard
          label="Compare baseline"
          value={effectiveCompare ?? "Off"}
          detail={baselineResult ? `${baselineResult.tookMillis} ms` : "side-by-side diff"}
          icon="imgKpiIconActiveProfile"
          tone={effectiveCompare ? "green" : "neutral"}
        />
        <MetricCard
          label="Latest query"
          value={latestMs}
          detail={result ? `${result.respondedShards}/${result.expectedShards} shards` : "P95"}
          icon="imgKpiIconLatestQuery"
          tone="green"
        />
        <MetricCard
          label="Signals"
          value={String(comps.length > 0 ? comps.length : 5)}
          detail="explainable"
          icon="imgKpiIconActiveProfile"
          tone="blue"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <section
          className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div>
            <h2 className="text-[13px] font-semibold leading-none text-[#0f172a]">Ranking test</h2>
            <p className="mt-1.5 text-[10px] leading-none text-[#475569]">
              Compare FULL_COMPOSITE, BM25F, BM25, and TF_IDF side by side.
            </p>
          </div>

          <form onSubmit={execute} className="flex flex-col gap-[9px]">
            <label
              className="flex h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px]"
              style={{ borderColor: "var(--studio-border)" }}
            >
              <FigmaIcon name="imgRankingQueryInputIcon" size={16} />
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Query expression (supports phrases & boolean operators)..."
                aria-label="Ranking diagnostic query"
                className="w-full bg-transparent text-[11px] text-[#0f172a] outline-none placeholder:text-[#475569]"
              />
            </label>

            <div className="grid gap-[8px] sm:grid-cols-2">
              <label
                className="flex h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px]"
                style={{ borderColor: "var(--studio-border)" }}
              >
                <FigmaIcon name="imgRankingProfileDropdownIcon" size={16} />
                <select
                  value={profile}
                  onChange={(e) => setProfile(e.target.value)}
                  aria-label="Primary ranking profile"
                  className="w-full bg-transparent text-[11px] text-[#0f172a] outline-none"
                >
                  <option value="FULL_COMPOSITE">Primary: FULL_COMPOSITE</option>
                  <option value="BM25F_PHRASE_PROXIMITY">Primary: BM25F_PHRASE_PROXIMITY</option>
                  <option value="BM25F">Primary: BM25F</option>
                  <option value="BM25">Primary: BM25</option>
                  <option value="TF_IDF">Primary: TF_IDF</option>
                </select>
              </label>

              <label
                className="flex h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px]"
                style={{ borderColor: "var(--studio-border)" }}
              >
                <FigmaIcon name="imgRankingProfileDropdownIcon" size={16} />
                <select
                  value={compareProfile}
                  onChange={(e) => setCompareProfile(e.target.value)}
                  aria-label="Compare against profile"
                  className="w-full bg-transparent text-[11px] text-[#475569] outline-none"
                >
                  <option value="">Compare: Off</option>
                  <option value="FULL_COMPOSITE">Compare: FULL_COMPOSITE</option>
                  <option value="BM25F_PHRASE_PROXIMITY">Compare: BM25F_PHRASE_PROXIMITY</option>
                  <option value="BM25F">Compare: BM25F</option>
                  <option value="BM25">Compare: BM25</option>
                  <option value="TF_IDF">Compare: TF_IDF</option>
                </select>
              </label>
            </div>

            <button
              type="submit"
              disabled={running}
              className="inline-flex h-[40px] w-full cursor-pointer items-center justify-center gap-[7px] rounded-[6px] bg-[var(--studio-accent)] px-[10px] text-[11px] font-semibold text-white transition-colors hover:bg-[#1765cc] disabled:opacity-50"
            >
              <FigmaIcon name="imgRunRankingDiagnosticIcon" size={15} className="brightness-0 invert" />
              {running
                ? "Running Test…"
                : effectiveCompare
                  ? `Compare ${profile} vs ${alternativeProfile}`
                  : "Run Test"}
            </button>
          </form>
        </section>

        <section
          className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div>
            <h2 className="text-[12px] font-semibold leading-none text-[#0f172a]">
              SearchExplanation
            </h2>
            <p className="mt-1.5 text-[9px] leading-none text-[#475569]">
              {activeHit
                ? `Result #${selectedHitIdx + 1} · score ${activeHit.score.toFixed(4)}`
                : "Submit a ranking test to inspect SearchExplanation signal contributions."}
            </p>
          </div>

          {!activeHit ? (
            <div className="flex flex-1 items-center justify-center rounded-[7px] border border-dashed border-[#e2e8f0] p-4 text-center text-[10px] text-[#94a3b8]">
              Select Run Test to evaluate signal weights across shards.
            </div>
          ) : comps.length === 0 ? (
            <pre className="font-mono-telemetry overflow-x-auto rounded-[7px] bg-[#f8fafc] p-2.5 text-[9px] text-[#475569]">
              {JSON.stringify(activeHit.explanation ?? { score: activeHit.score }, null, 2)}
            </pre>
          ) : (
            <div className="space-y-2">
              {comps.map((c, idx) => {
                const rawVal = Number(c.weightedContribution ?? c.score ?? 0);
                const pct = Math.min(100, Math.max(4, Math.round((Math.abs(rawVal) / maxContrib) * 100)));
                const label = c.signal ?? c.name ?? `Signal ${idx + 1}`;
                return (
                  <div
                    key={`${label}-${idx}`}
                    className="grid grid-cols-[1fr_1fr_54px] items-center gap-[6px] text-[9px]"
                  >
                    <span className="truncate text-[#475569]" title={c.description ?? label}>
                      {label}
                    </span>
                    <div className="h-[5px] overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                      <div
                        className="h-full rounded-[3px] bg-[#1a73e8]"
                        style={{ width: `${pct}%` }}
                      />
                    </div>
                    <span className="text-right font-mono-telemetry font-medium text-[#0f172a] tabular-nums-metric">
                      {rawVal.toFixed(3)}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>

      {error && (
        <div
          className="flex items-start gap-2 rounded-[9px] border p-3 text-xs"
          style={{
            backgroundColor: "#fef2f2",
            borderColor: "#fecaca",
            color: "#dc2626"
          }}
        >
          <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      <StudioTableCard
        title={
          baselineResult && effectiveCompare
            ? `Ranked results (${profile} vs ${effectiveCompare})`
            : "Ranked results"
        }
        rightMeta={
          result ? (
            <span className="font-mono-telemetry text-[10px] text-[#475569]">
              {result.totalHits} total · {result.tookMillis} ms
              {baselineResult ? ` (vs ${baselineResult.tookMillis} ms)` : ""}
            </span>
          ) : undefined
        }
        empty={!result || result.hits.length === 0}
        emptyMessage={
          result
            ? "Query matched 0 documents across responsive shards."
            : "No test executed yet. Click Run Test above to populate ranked hits."
        }
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconRank">RANK</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconDocument">DOCUMENT</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconScore">SCORE</StudioTableHeading>
              {baselineResult && (
                <StudioTableHeading icon="imgHeaderIconRank">VS BASELINE</StudioTableHeading>
              )}
              <StudioTableHeading icon="imgHeaderIconProfile">PROFILE</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {(result?.hits ?? []).map((hit, idx) => {
              const selected = idx === selectedHitIdx;
              const rank = idx + 1;
              const base = baselineRankByDoc.get(`${hit.shardId}:${hit.docId}`);
              const shift = base ? base.rank - rank : null;
              return (
                <tr
                  key={`${hit.shardId}-${hit.docId}`}
                  onClick={() => setSelectedHitIdx(idx)}
                  className={`cursor-pointer ${selected ? "bg-[#eff6ff]" : "hover:bg-[#f8fafc]"}`}
                >
                  <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">{rank}</td>
                  <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                    {hit.title || hit.docId}
                  </td>
                  <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                    {hit.score.toFixed(4)}
                  </td>
                  {baselineResult && (
                    <td className="px-2.5 py-[6px] font-mono-telemetry">
                      {base ? (
                        <span
                          className={`inline-flex items-center gap-1 rounded-[8px] px-1.5 py-0.5 font-semibold ${
                            shift && shift > 0
                              ? "bg-[#ecfdf5] text-[#059669]"
                              : shift && shift < 0
                                ? "bg-[#fffbeb] text-[#d97706]"
                                : "bg-[#f1f5f9] text-[#475569]"
                          }`}
                        >
                          {shift && shift > 0
                            ? `↑ +${shift}`
                            : shift && shift < 0
                              ? `↓ ${shift}`
                              : "="}
                          <span className="font-normal opacity-75">
                            (#{base.rank} · {base.score.toFixed(2)})
                          </span>
                        </span>
                      ) : (
                        <span className="inline-flex rounded-[8px] bg-[#eff6ff] px-1.5 py-0.5 font-semibold text-[#1a73e8]">
                          NEW in top 10
                        </span>
                      )}
                    </td>
                  )}
                  <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                    {hit.explanation?.profile ?? profile}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}
