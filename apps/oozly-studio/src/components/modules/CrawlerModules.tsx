"use client";

import React, { useState } from "react";
import { AlertCircle, CheckCircle2, Globe, Lock, Plus, ServerCrash, Users } from "lucide-react";
import { canPerformOperatorActions, ingestCrawlSeeds, StudioApiError } from "@/lib/studio-client";
import type { CrawlerOverview, ServiceHealthItem, StudioRole } from "@/lib/types";
import { HorizontalBarChart } from "../TelemetryCharts";

interface CrawlerModuleProps {
  crawler: CrawlerOverview | null;
  services: ServiceHealthItem[];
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
      className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border p-4 text-xs"
      style={{
        backgroundColor: "rgba(239, 68, 68, 0.1)",
        borderColor: "rgba(239, 68, 68, 0.35)",
        color: "#fca5a5"
      }}
    >
      <div className="flex items-start gap-2.5">
        <ServerCrash className="h-4 w-4 shrink-0 mt-0.5" />
        <div>
          <p className="font-semibold">{title}</p>
          <p className="mt-0.5 opacity-90">{message}</p>
        </div>
      </div>
      <button
        type="button"
        onClick={onRetry}
        className="rounded-xl border px-3 py-1.5 font-medium"
        style={{ borderColor: "rgba(239, 68, 68, 0.45)" }}
      >
        Retry Probe
      </button>
    </div>
  );
}

export function CrawlJobsModule({
  crawler,
  role,
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const [seedText, setSeedText] = useState("https://docs.oozly.dev/");
  const [priority, setPriority] = useState(100);
  const [submitting, setSubmitting] = useState(false);
  const [feedback, setFeedback] = useState<{ kind: "ok" | "err"; text: string } | null>(null);

  const allowed = canPerformOperatorActions(role);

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
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      {/* Seed ingestion control card */}
      <div
        className="rounded-2xl border p-5"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold">Seed URL Ingestion Job</h2>
            <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
              Submit permitted seed URLs into Crawler Coordinator&apos;s SSRF-validated frontier.
            </p>
          </div>
          {!allowed && (
            <span
              className="inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-[11px] font-medium"
              style={{
                borderColor: "var(--studio-border-strong)",
                color: "var(--studio-amber)"
              }}
            >
              <Lock className="h-3 w-3" />
              Requires OPERATOR or ADMIN role
            </span>
          )}
        </div>

        <form onSubmit={handleSeedSubmit} className="space-y-3">
          <div className="grid gap-3 md:grid-cols-[1fr_140px]">
            <textarea
              rows={2}
              value={seedText}
              disabled={!allowed || submitting}
              onChange={(e) => setSeedText(e.target.value)}
              placeholder="One URL per line (e.g. https://example.org/docs)"
              className="w-full rounded-xl border p-3 font-mono-telemetry text-xs outline-none disabled:opacity-50"
              style={{
                backgroundColor: "var(--studio-elevated)",
                borderColor: "var(--studio-border-strong)"
              }}
            />
            <div>
              <label className="mb-1 block text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                Priority (1–1000)
              </label>
              <input
                type="number"
                min={1}
                max={1000}
                value={priority}
                disabled={!allowed || submitting}
                onChange={(e) => setPriority(Number(e.target.value) || 100)}
                className="w-full rounded-xl border px-3 py-2 font-mono-telemetry text-xs outline-none disabled:opacity-50"
                style={{
                  backgroundColor: "var(--studio-elevated)",
                  borderColor: "var(--studio-border-strong)"
                }}
              />
            </div>
          </div>

          <div className="flex flex-wrap items-center justify-between gap-3">
            <button
              type="submit"
              disabled={!allowed || submitting}
              className="inline-flex items-center gap-1.5 rounded-xl px-4 py-2 text-xs font-semibold text-white disabled:opacity-40"
              style={{ backgroundColor: "var(--studio-accent-strong)" }}
            >
              <Plus className="h-3.5 w-3.5" />
              {submitting ? "Enqueuing Seeds…" : "Enqueue Seed URLs"}
            </button>

            {feedback && (
              <span
                className="inline-flex items-center gap-1.5 text-xs"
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
            )}
          </div>
        </form>
      </div>

      {/* Domain budgets table */}
      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="flex items-center justify-between border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Domain Politeness & Crawl Budgets</h2>
          <span className="font-mono-telemetry text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            {crawler?.domains.length ?? 0} domains
          </span>
        </div>

        {!crawler || crawler.domains.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            {errorMessage
              ? "Domain crawl budgets unavailable while Crawler Coordinator is offline."
              : "No domains registered in crawl_domains yet. Enqueue seed URLs above to start."}
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
                <tr>
                  <th className="px-4 py-2.5 font-medium">Domain</th>
                  <th className="px-4 py-2.5 font-medium">Status</th>
                  <th className="px-4 py-2.5 font-medium">Budget Usage</th>
                  <th className="px-4 py-2.5 font-medium">Concurrency</th>
                  <th className="px-4 py-2.5 font-medium">Delay (ms)</th>
                  <th className="px-4 py-2.5 font-medium">Next Allowed</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
                {crawler.domains.map((dom) => {
                  const pct =
                    dom.maxPages > 0 ? Math.min(100, Math.round((dom.pagesFetched / dom.maxPages) * 100)) : 0;
                  return (
                    <tr key={dom.domain} className="hover:bg-slate-800/30">
                      <td className="px-4 py-3 font-medium">
                        <span className="inline-flex items-center gap-1.5">
                          <Globe className="h-3.5 w-3.5" style={{ color: "var(--studio-accent)" }} />
                          {dom.domain}
                        </span>
                      </td>
                      <td className="px-4 py-3 font-mono-telemetry">{dom.status}</td>
                      <td className="px-4 py-3">
                        <div className="flex items-center gap-2">
                          <span className="font-mono-telemetry">
                            {dom.pagesFetched} / {dom.maxPages}
                          </span>
                          <div className="h-1.5 w-20 rounded-full bg-slate-800">
                            <div
                              className="h-full rounded-full"
                              style={{ width: `${pct}%`, backgroundColor: "var(--studio-emerald)" }}
                            />
                          </div>
                        </div>
                      </td>
                      <td className="px-4 py-3 font-mono-telemetry">{dom.maxConcurrency}</td>
                      <td className="px-4 py-3 font-mono-telemetry">{dom.crawlDelayMs} ms</td>
                      <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                        {dom.nextAllowedAt ? new Date(dom.nextAllowedAt).toLocaleTimeString() : "Ready"}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}

export function CrawlerWorkersModule({
  crawler,
  services,
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const crawlerServices = services.filter(
    (s) => s.id === "crawler-coordinator" || s.id === "fetcher-worker"
  );

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-4 md:grid-cols-2">
        {crawlerServices.map((svc) => (
          <div
            key={svc.id}
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
          >
            <div className="flex items-center justify-between">
              <div>
                <h3 className="text-sm font-semibold">{svc.name}</h3>
                <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                  Port {svc.port} · {svc.role}
                </p>
              </div>
              <span
                className="rounded-lg px-2.5 py-1 font-mono-telemetry text-xs font-semibold"
                style={{
                  backgroundColor:
                    svc.status === "UP" ? "rgba(16,185,129,0.16)" : "rgba(239,68,68,0.16)",
                  color: svc.status === "UP" ? "var(--studio-emerald)" : "var(--studio-crimson)"
                }}
              >
                {svc.status}
              </span>
            </div>
            <div className="mt-3 flex items-center justify-between text-xs tabular-nums-metric" style={{ color: "var(--studio-ink-muted)" }}>
              <span>Probe Latency: {svc.responseTimeMs ?? "—"} ms</span>
              <span>JVM Used: {svc.jvmMemoryUsedMb !== null ? `${svc.jvmMemoryUsedMb} MB` : "—"}</span>
            </div>
          </div>
        ))}
      </div>

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="flex items-center justify-between border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <div className="flex items-center gap-2">
            <Users className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
            <h2 className="text-sm font-semibold">Active Worker Leases & Heartbeats</h2>
          </div>
          <span className="font-mono-telemetry text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            {crawler?.activeWorkers.length ?? 0} active lease owners
          </span>
        </div>

        {!crawler || crawler.activeWorkers.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No active crawler worker leases right now. Workers appear here while holding URL leases.
          </div>
        ) : (
          <table className="w-full text-left text-xs">
            <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
              <tr>
                <th className="px-4 py-2.5 font-medium">Worker Lease Owner</th>
                <th className="px-4 py-2.5 font-medium">Active Leases</th>
                <th className="px-4 py-2.5 font-medium">Earliest Expiry</th>
                <th className="px-4 py-2.5 font-medium">Latest Expiry</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
              {crawler.activeWorkers.map((w) => (
                <tr key={w.leaseOwner}>
                  <td className="px-4 py-3 font-mono-telemetry font-medium">{w.leaseOwner}</td>
                  <td className="px-4 py-3 font-mono-telemetry">{w.activeLeases}</td>
                  <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                    {w.earliestExpiry ? new Date(w.earliestExpiry).toLocaleTimeString() : "—"}
                  </td>
                  <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                    {w.latestExpiry ? new Date(w.latestExpiry).toLocaleTimeString() : "—"}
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

export function CrawlFrontierModule({
  crawler,
  errorMessage,
  onRefresh
}: CrawlerModuleProps) {
  const [statusFilter, setStatusFilter] = useState<string>("ALL");

  const statusEntries = Object.entries(crawler?.statusCounts ?? {});
  const items = (crawler?.recentFrontierItems ?? []).filter(
    (item) => statusFilter === "ALL" || item.status === statusFilter
  );

  const barItems = statusEntries.map(([status, count]) => ({
    label: status,
    value: count,
    color:
      status === "FETCHED"
        ? "var(--studio-emerald)"
        : status === "LEASED"
          ? "var(--studio-accent)"
          : status === "FAILED"
            ? "var(--studio-crimson)"
            : "var(--studio-amber)"
  }));

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Crawler Coordinator Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <HorizontalBarChart
        title="Durable Frontier Queue Distribution"
        subtitle="PostgreSQL crawl_frontier counts grouped by lease & fetch lifecycle status"
        items={barItems}
        emptyMessage="No frontier URL counts reported yet."
      />

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="flex flex-wrap items-center justify-between gap-2 border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Recent Frontier URLs</h2>
          <select
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="rounded-xl border px-3 py-1.5 text-xs outline-none"
            style={{
              backgroundColor: "var(--studio-elevated)",
              borderColor: "var(--studio-border-strong)"
            }}
          >
            <option value="ALL">All Statuses</option>
            {statusEntries.map(([st]) => (
              <option key={st} value={st}>
                {st}
              </option>
            ))}
          </select>
        </div>

        {items.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No frontier URLs match the selected filter.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
                <tr>
                  <th className="px-4 py-2.5 font-medium">Canonical URL</th>
                  <th className="px-4 py-2.5 font-medium">Status</th>
                  <th className="px-4 py-2.5 font-medium">Depth / Prio</th>
                  <th className="px-4 py-2.5 font-medium">Retries</th>
                  <th className="px-4 py-2.5 font-medium">HTTP / Error</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
                {items.map((row) => (
                  <tr key={row.urlHash} className="hover:bg-slate-800/30">
                    <td className="max-w-xs truncate px-4 py-3 font-mono-telemetry text-[11px]" title={row.canonicalUrl}>
                      {row.canonicalUrl}
                    </td>
                    <td className="px-4 py-3 font-mono-telemetry">{row.status}</td>
                    <td className="px-4 py-3 font-mono-telemetry">
                      d={row.depth} · p={row.priority}
                    </td>
                    <td className="px-4 py-3 font-mono-telemetry">{row.retryCount}</td>
                    <td className="max-w-xs truncate px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: row.lastError ? "var(--studio-crimson)" : "var(--studio-ink-muted)" }}>
                      {row.lastHttpStatus ? `HTTP ${row.lastHttpStatus}` : "—"}
                      {row.lastError ? ` · ${row.lastError}` : ""}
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
