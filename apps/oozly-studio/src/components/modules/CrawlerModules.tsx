"use client";

import React, { useState } from "react";
import { AlertCircle, CheckCircle2, ServerCrash } from "lucide-react";
import { canPerformOperatorActions, ingestCrawlSeeds, StudioApiError } from "@/lib/studio-client";
import type {
  CrawlerOverview,
  ServiceHealthItem,
  StudioRole,
  TelemetryHistoryPoint
} from "@/lib/types";
import { AreaTelemetryChart } from "../TelemetryCharts";
import {
  DistributionCard,
  FigmaIcon,
  MetricCard,
  StudioTableCard,
  StudioTableHeading
} from "../StudioPrimitives";

interface CrawlerModuleProps {
  crawler: CrawlerOverview | null;
  services: ServiceHealthItem[];
  history?: TelemetryHistoryPoint[];
  role: StudioRole;
  errorMessage?: string;
  onRefresh: () => void;
}

export function SubsystemOfflineBanner({
  title,
  message,
  onRetry
}: {
  title: string;
  message: string;
  onRetry: () => void;
}) {
  return (
    <div
      className="flex flex-wrap items-center justify-between gap-3 rounded-[9px] border px-3.5 py-2.5 text-xs"
      style={{
        backgroundColor: "#fef2f2",
        borderColor: "#fecaca",
        color: "#dc2626"
      }}
    >
      <div className="flex items-start gap-2.5">
        <ServerCrash className="mt-0.5 h-4 w-4 shrink-0" />
        <div>
          <p className="font-semibold">{title}</p>
          <p className="mt-0.5 text-[11px] opacity-90">{message}</p>
        </div>
      </div>
      <button
        type="button"
        onClick={onRetry}
        className="rounded-[6px] border border-[#fecaca] bg-white px-2.5 py-1 text-[10px] font-semibold text-[#dc2626] hover:bg-[#fef2f2]"
      >
        Retry Probe
      </button>
    </div>
  );
}

export function CrawlJobsModule({
  crawler,
  history = [],
  role,
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const [seedText, setSeedText] = useState("https://docs.oozly.dev/");
  const [priority, setPriority] = useState(500);
  const [submitting, setSubmitting] = useState(false);
  const [feedback, setFeedback] = useState<{ kind: "ok" | "err"; text: string } | null>(null);

  const allowed = canPerformOperatorActions(role);
  const pendingUrls = crawler?.statusCounts.PENDING ?? 0;
  const leasedUrls = crawler?.statusCounts.LEASED ?? 0;
  const pagesFetched = crawler?.domains.reduce((sum, domain) => sum + domain.pagesFetched, 0) ?? 0;
  const crawlBudget = crawler?.domains.reduce((sum, domain) => sum + domain.maxPages, 0) ?? 0;
  const budgetPct = crawlBudget > 0 ? Math.min(100, Math.round((pagesFetched / crawlBudget) * 100)) : 0;

  const handleSeedSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!allowed) return;
    const urls = seedText
      .split(/\r?\n|,/)
      .map((s) => s.trim())
      .filter(Boolean);
    if (urls.length === 0) return;

    setSubmitting(true);
    setFeedback(null);
    try {
      const res = await ingestCrawlSeeds(urls, priority);
      setFeedback({
        kind: "ok",
        text: `Ingested seeds — accepted: ${res.accepted}, duplicates: ${res.duplicates}, rejected: ${res.rejected}.`
      });
      onRefresh();
    } catch (err) {
      setFeedback({
        kind: "err",
        text: err instanceof StudioApiError ? err.message : "Failed to submit seed URLs."
      });
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div
        className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div>
          <h2 className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">
            Enqueue crawl job
          </h2>
          <p className="mt-1.5 text-[10px] leading-none text-[var(--studio-ink-secondary)]">
            One HTTPS seed URL per line
          </p>
        </div>

        <form onSubmit={handleSeedSubmit} className="flex flex-col gap-[8px]">
          <label
            className="flex min-h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px] py-[5px]"
            style={{ borderColor: "var(--studio-border)" }}
          >
            <FigmaIcon name="imgSeedUrlTextareaIcon" size={16} />
            <textarea
              rows={2}
              value={seedText}
              disabled={!allowed || submitting}
              onChange={(e) => setSeedText(e.target.value)}
              placeholder="One HTTPS seed URL per line"
              aria-label="Seed URLs"
              className="min-h-7 w-full resize-y bg-transparent font-mono-telemetry text-[10px] leading-4 text-[var(--studio-ink-secondary)] outline-none disabled:opacity-50"
            />
          </label>

          <label
            className="flex h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px]"
            style={{ borderColor: "var(--studio-border)" }}
          >
            <FigmaIcon name="imgPriorityInputIcon" size={16} />
            <span className="sr-only">Priority</span>
            <input
              type="number"
              min={1}
              max={1000}
              value={priority}
              disabled={!allowed || submitting}
              onChange={(e) => setPriority(Number(e.target.value) || 500)}
              className="w-full bg-transparent text-[11px] text-[var(--studio-ink-secondary)] outline-none disabled:opacity-50"
              aria-label="Priority (1–1,000)"
            />
            <span className="shrink-0 text-[10px] text-[var(--studio-ink-muted)]">range 1–1,000</span>
          </label>

          <div className="flex flex-wrap items-center justify-between gap-3">
            {feedback ? (
              <span
                className="inline-flex items-center gap-1.5 text-[11px]"
                style={{
                  color: feedback.kind === "ok" ? "var(--studio-emerald)" : "var(--studio-crimson)"
                }}
              >
                {feedback.kind === "ok" ? (
                  <CheckCircle2 className="h-3.5 w-3.5" />
                ) : (
                  <AlertCircle className="h-3.5 w-3.5" />
                )}
                {feedback.text}
              </span>
            ) : (
              <span />
            )}

            <button
              type="submit"
              disabled={!allowed || submitting}
              className="inline-flex h-[40px] items-center gap-[7px] rounded-[6px] bg-[var(--studio-accent)] px-[12px] text-[11px] font-semibold text-white transition-colors hover:bg-[#1765cc] disabled:opacity-40"
            >
              <FigmaIcon name="imgEnqueueCtaIcon" size={15} className="brightness-0 invert" />
              {submitting ? "Enqueuing…" : "Enqueue"}
            </button>
          </div>
        </form>
      </div>

      {!allowed && (
        <div className="flex items-center gap-[6px] bg-[#eff6ff] px-[9px] py-[7px] text-[10px] font-medium text-[var(--studio-accent)]">
          <FigmaIcon name="imgRbacLockIcon" size={14} />
          <span>VIEWER · enqueue requires OPERATOR or ADMIN</span>
        </div>
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Queued jobs"
          value={pendingUrls.toLocaleString()}
          detail={`${leasedUrls} running`}
          icon="imgKpiIconQueuedJobs"
          tone="blue"
        />
        <MetricCard
          label="Budget used"
          value={pagesFetched.toLocaleString()}
          detail={`of ${crawlBudget.toLocaleString()} URLs`}
          icon="imgKpiIconBudgetUsed"
          tone="green"
        />
        <MetricCard
          label="Priority range"
          value="1–1,000"
          detail={`default ${priority}`}
          icon="imgKpiIconPriorityRange"
          tone="blue"
        />
        <MetricCard
          label="Access"
          value={role}
          detail={allowed ? "operator access" : "read only"}
          icon="imgRbacLockIcon"
          tone={allowed ? "green" : "amber"}
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Domain budget"
          subtitle="Fetched URLs over live telemetry"
          labels={history.map((point) => point.label)}
          series={[
            {
              key: "fetched",
              label: "Used",
              color: "#1a73e8",
              values: history.map((point) => point.fetchedPages)
            }
          ]}
          emptyMessage="Waiting for crawler fetch activity…"
        />
        <DistributionCard
          title="Recent enqueue activity"
          subtitle="Current distribution"
          rows={[
            { label: "Active domains", value: String(crawler?.domains.length ?? 0) },
            { label: "Budget used", value: `${budgetPct}%` },
            { label: "Pending frontier", value: pendingUrls.toLocaleString() }
          ]}
        />
      </div>

      <StudioTableCard
        title="Domain crawl budgets"
        rightMeta={
          <span className="font-mono-telemetry text-[10px] text-[var(--studio-ink-muted)]">
            {crawler?.domains.length ?? 0} domains
          </span>
        }
        empty={!crawler || crawler.domains.length === 0}
        emptyMessage={
          errorMessage
            ? "Domain crawl budgets unavailable while Crawler Coordinator is offline."
            : "No domains registered in crawl_domains yet. Enqueue seed URLs above to start."
        }
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconDomain">DOMAIN</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconBudget">BUDGET</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconUsed">USED</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconDelay">DELAY</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconState">STATE</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {(crawler?.domains ?? []).map((dom) => (
              <tr key={dom.domain}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">{dom.domain}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {dom.maxPages.toLocaleString()}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {dom.pagesFetched.toLocaleString()}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {dom.crawlDelayMs.toLocaleString()} ms
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {dom.status}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function CrawlerWorkersModule({
  crawler,
  services,
  history = [],
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const crawlerServices = services.filter(
    (s) => s.id === "crawler-coordinator" || s.id === "fetcher-worker"
  );
  const activeLeaseCount = crawler?.activeWorkers.reduce((sum, worker) => sum + worker.activeLeases, 0) ?? 0;
  const activeWorkers = crawler?.activeWorkers ?? [];
  const expiries = activeWorkers
    .flatMap((worker) => [worker.earliestExpiry, worker.latestExpiry])
    .filter((expiry): expiry is string => expiry !== null)
    .map((expiry) => new Date(expiry).getTime())
    .filter(Number.isFinite)
    .sort((a, b) => a - b);
  const upCrawlerServices = crawlerServices.filter((svc) => svc.status === "UP").length;

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Active leases"
          value={activeLeaseCount.toLocaleString()}
          detail={`${activeWorkers.length} lease owners`}
          icon="imgKpiIconActiveLeases"
          tone="green"
        />
        <MetricCard
          label="Fetcher slots"
          value={activeWorkers.length > 0 ? `${activeLeaseCount}` : "0"}
          detail="active worker leases"
          icon="imgKpiIconFetcherSlots"
          tone="blue"
        />
        <MetricCard
          label="Lease expiry"
          value={
            expiries.length > 0
              ? new Date(expiries[0]).toLocaleTimeString([], { hour12: false })
              : "—"
          }
          detail="next due"
          icon="imgKpiIconLeaseExpiry"
          tone="amber"
        />
        <MetricCard
          label="Workers"
          value={`${upCrawlerServices} / ${crawlerServices.length}`}
          detail={upCrawlerServices === crawlerServices.length ? "healthy" : "check health"}
          icon="imgKpiIconActiveLeases"
          tone={upCrawlerServices === crawlerServices.length ? "green" : "amber"}
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Fetcher utilization"
          subtitle="Recent telemetry snapshots"
          labels={history.map((point) => point.label)}
          series={[
            {
              key: "indexed",
              label: "Indexed",
              color: "#1a73e8",
              values: history.map((point) => point.totalIndexedDocs)
            },
            {
              key: "fetched",
              label: "Fetched",
              color: "#059669",
              values: history.map((point) => point.fetchedPages)
            }
          ]}
          emptyMessage="Waiting for fetcher telemetry…"
        />
        <DistributionCard
          title="Lease activity"
          subtitle="Current distribution"
          rows={[
            { label: "Active lease owners", value: String(activeWorkers.length) },
            { label: "Active URL leases", value: activeLeaseCount.toLocaleString() },
            {
              label: "Service probes",
              value: `${upCrawlerServices} / ${crawlerServices.length} UP`
            }
          ]}
        />
      </div>

      <StudioTableCard
        title="Worker leases"
        rightMeta={
          <span className="font-mono-telemetry text-[10px] text-[var(--studio-ink-muted)]">
            {activeWorkers.length} active lease owners
          </span>
        }
        empty={!crawler || activeWorkers.length === 0}
        emptyMessage="No active crawler worker leases right now. Workers appear here while holding URL leases."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconWorker">WORKER</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconLeaseOwner">LEASE OWNER</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconExpires">EXPIRES</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconFetcher">LEASES</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconState">STATE</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {activeWorkers.map((w, index) => (
              <tr key={w.leaseOwner}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  worker-{String(index + 1).padStart(2, "0")}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{w.leaseOwner}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {w.earliestExpiry
                    ? new Date(w.earliestExpiry).toLocaleTimeString([], { hour12: false })
                    : "—"}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {w.activeLeases}
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">ACTIVE</td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function CrawlFrontierModule({
  crawler,
  history = [],
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const [statusFilter, setStatusFilter] = useState<string>("ALL");
  const [searchQuery, setSearchQuery] = useState("");

  const statusEntries = Object.entries(crawler?.statusCounts ?? {});
  const totalFrontier = statusEntries.reduce((sum, [, count]) => sum + count, 0);
  const fetchedCount = crawler?.statusCounts.FETCHED ?? 0;
  const failedCount = crawler?.statusCounts.FAILED ?? 0;
  const pendingCount = crawler?.statusCounts.PENDING ?? 0;
  const leasedCount = crawler?.statusCounts.LEASED ?? 0;
  const failedPct =
    totalFrontier > 0 ? `${((failedCount / totalFrontier) * 100).toFixed(1)}%` : "0%";

  const normalizedQuery = searchQuery.trim().toLowerCase();
  const items = (crawler?.recentFrontierItems ?? []).filter((item) => {
    const matchesStatus = statusFilter === "ALL" || item.status === statusFilter;
    const matchesSearch =
      !normalizedQuery ||
      item.canonicalUrl.toLowerCase().includes(normalizedQuery) ||
      item.domain.toLowerCase().includes(normalizedQuery) ||
      (item.lastError ?? "").toLowerCase().includes(normalizedQuery);
    return matchesStatus && matchesSearch;
  });

  const filterChips = ["ALL", "PENDING", "FETCHED", "FAILED"];

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="PENDING"
          value={pendingCount.toLocaleString()}
          detail="waiting"
          icon="imgKpiIconPending"
          tone="blue"
        />
        <MetricCard
          label="FETCHED"
          value={fetchedCount.toLocaleString()}
          detail="complete"
          icon="imgKpiIconFetched"
          tone="green"
        />
        <MetricCard
          label="FAILED"
          value={failedCount.toLocaleString()}
          detail={failedPct}
          icon="imgKpiIconFailed"
          tone={failedCount > 0 ? "red" : "neutral"}
        />
        <MetricCard
          label="Frontier size"
          value={totalFrontier.toLocaleString()}
          detail="URLs"
          icon="imgKpiIconFrontierSize"
          tone="blue"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="URL state distribution"
          subtitle="Recent telemetry snapshots"
          labels={history.map((point) => point.label)}
          series={[
            {
              key: "fetched",
              label: "URL state distribution",
              color: "#1a73e8",
              values: history.map((point) => point.fetchedPages)
            }
          ]}
          emptyMessage="No frontier URL trend reported yet."
        />
        <DistributionCard
          title="Fetch volume"
          subtitle="Current distribution"
          rows={[
            { label: "Fetched URLs", value: fetchedCount.toLocaleString() },
            { label: "Pending URLs", value: pendingCount.toLocaleString() },
            { label: "Leased / Failed", value: `${leasedCount} / ${failedCount}` }
          ]}
        />
      </div>

      <label
        className="flex h-[40px] items-center gap-[8px] rounded-[6px] border bg-white px-[10px]"
        style={{ borderColor: "var(--studio-border)" }}
      >
        <FigmaIcon name="imgFrontierUrlSearchIcon" size={16} />
        <input
          type="search"
          value={searchQuery}
          onChange={(e) => setSearchQuery(e.target.value)}
          placeholder="Search URLs, domains, or paths…"
          aria-label="Search frontier URLs"
          className="w-full bg-transparent text-[11px] text-[#0f172a] outline-none placeholder:text-[#475569]"
        />
      </label>

      <div
        className="flex min-h-[40px] flex-wrap items-center gap-[8px] rounded-[6px] border bg-white px-[10px] py-1.5"
        style={{ borderColor: "var(--studio-border)" }}
        role="group"
        aria-label="Frontier status filter"
      >
        <FigmaIcon name="imgFrontierStatusFilterIcon" size={16} />
        {filterChips.map((chip, idx) => {
          const active = statusFilter === chip;
          return (
            <React.Fragment key={chip}>
              {idx > 0 && <span className="text-[11px] text-[#cbd5e1]">·</span>}
              <button
                type="button"
                onClick={() => setStatusFilter(chip)}
                className={`text-[11px] transition-colors ${
                  active ? "font-semibold text-[#1a73e8]" : "font-normal text-[#475569] hover:text-[#0f172a]"
                }`}
              >
                {chip === "ALL" ? "All statuses" : chip}
              </button>
            </React.Fragment>
          );
        })}
      </div>

      <StudioTableCard
        title="Frontier URLs"
        rightMeta={
          <span className="font-mono-telemetry text-[10px] text-[var(--studio-ink-muted)]">
            {items.length} matching URLs
          </span>
        }
        empty={items.length === 0}
        emptyMessage="No frontier URLs match the selected filter."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconUrl">URL</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconStatus">STATUS</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconDepth">DEPTH</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconLastFetch">LAST FETCH</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconHttp">HTTP</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {items.map((row) => (
              <tr key={row.urlHash}>
                <td className="max-w-xs truncate px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]" title={row.canonicalUrl}>
                  {row.canonicalUrl}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{row.status}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {row.depth}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {row.nextFetchAt
                    ? new Date(row.nextFetchAt).toLocaleTimeString([], { hour12: false })
                    : "—"}
                </td>
                <td
                  className="max-w-[160px] truncate px-2.5 py-[6px] pr-0 font-mono-telemetry"
                  style={{ color: row.lastError ? "var(--studio-crimson)" : "#475569" }}
                  title={row.lastError ?? undefined}
                >
                  {row.lastHttpStatus ? `${row.lastHttpStatus}` : "—"}
                  {row.lastError ? ` · ${row.lastError}` : ""}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}
