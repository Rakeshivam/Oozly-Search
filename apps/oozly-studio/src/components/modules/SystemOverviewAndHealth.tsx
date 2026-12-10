"use client";

import React from "react";
import { Activity, Cpu, Database, Globe, HeartPulse, ServerCrash } from "lucide-react";
import type {
  StudioTelemetrySnapshot,
  TelemetryHistoryPoint
} from "@/lib/types";
import { AreaTelemetryChart, HorizontalBarChart } from "../TelemetryCharts";

export function SystemOverviewModule({
  snapshot,
  history,
  onSelectModule
}: {
  snapshot: StudioTelemetrySnapshot | null;
  history: TelemetryHistoryPoint[];
  onSelectModule: (id: string) => void;
}) {
  const totalLiveDocs = (snapshot?.cluster?.latestManifests ?? []).reduce(
    (sum, m) => sum + m.totalLiveDocs,
    0
  );
  const frontierCounts = Object.entries(snapshot?.crawler?.statusCounts ?? {});
  const totalQueued = frontierCounts.reduce((acc, [, v]) => acc + v, 0);
  const upServices = (snapshot?.services ?? []).filter((s) => s.status === "UP").length;
  const totalServices = snapshot?.services.length ?? 0;
  const p95 = snapshot?.analytics?.latency.p95Ms ?? 0;

  const profileBars = Object.entries(snapshot?.analytics?.profileCounts ?? {}).map(([k, v]) => ({
    label: k,
    value: v,
    color: "var(--studio-accent)"
  }));

  const frontierBars = frontierCounts.map(([k, v]) => ({
    label: k,
    value: v,
    color: k === "FAILED" ? "var(--studio-crimson)" : "var(--studio-emerald)"
  }));

  return (
    <div className="space-y-5">
      {snapshot && snapshot.errors.length > 0 && (
        <div
          className="rounded-2xl border p-4 text-xs"
          style={{
            backgroundColor: "rgba(245, 158, 11, 0.1)",
            borderColor: "rgba(245, 158, 11, 0.3)",
            color: "#fcd34d"
          }}
        >
          <p className="font-semibold">Partial Backend Telemetry ({snapshot.errors.length} subsystems offline)</p>
          <ul className="mt-1 list-disc pl-5 space-y-0.5">
            {snapshot.errors.map((e) => (
              <li key={e.subsystem}>
                <strong>{e.subsystem}</strong>: {e.message}
              </li>
            ))}
          </ul>
        </div>
      )}

      {/* Top KPI Ribbon */}
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <button
          type="button"
          onClick={() => onSelectModule("index-segments")}
          className="rounded-2xl border p-4 text-left transition-colors hover:border-sky-500/40"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            <span>Indexed Documents</span>
            <Database className="h-4 w-4" style={{ color: "var(--studio-emerald)" }} />
          </div>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {totalLiveDocs.toLocaleString()}
          </p>
          <p className="mt-1 text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
            Across {snapshot?.cluster?.latestManifests.length ?? 0} active shard manifests
          </p>
        </button>

        <button
          type="button"
          onClick={() => onSelectModule("crawl-frontier")}
          className="rounded-2xl border p-4 text-left transition-colors hover:border-sky-500/40"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            <span>Crawl Frontier URLs</span>
            <Globe className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
          </div>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {totalQueued.toLocaleString()}
          </p>
          <p className="mt-1 text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
            {snapshot?.crawler?.activeWorkers.length ?? 0} active worker lease owners
          </p>
        </button>

        <button
          type="button"
          onClick={() => onSelectModule("query-latency")}
          className="rounded-2xl border p-4 text-left transition-colors hover:border-sky-500/40"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            <span>Search P95 Latency</span>
            <Activity className="h-4 w-4" style={{ color: "var(--studio-amber)" }} />
          </div>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {p95.toFixed(1)} ms
          </p>
          <p className="mt-1 text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
            {(snapshot?.analytics?.totalQueries ?? 0).toLocaleString()} queries recorded
          </p>
        </button>

        <button
          type="button"
          onClick={() => onSelectModule("service-health")}
          className="rounded-2xl border p-4 text-left transition-colors hover:border-sky-500/40"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            <span>Cluster Microservices</span>
            <HeartPulse
              className="h-4 w-4"
              style={{
                color:
                  totalServices > 0 && upServices === totalServices
                    ? "var(--studio-emerald)"
                    : "var(--studio-crimson)"
              }}
            />
          </div>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {upServices}/{totalServices} UP
          </p>
          <p className="mt-1 text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
            Live Actuator probes every 3s via SSE
          </p>
        </button>
      </div>

      {/* Charts grid */}
      <div className="grid gap-5 lg:grid-cols-2">
        <AreaTelemetryChart
          title="Query Latency Stream (P50 vs P95)"
          subtitle="Live rolling percentile curve pushed over SSE"
          labels={history.map((h) => h.label)}
          unit=" ms"
          series={[
            { key: "p95", label: "P95", color: "#f59e0b", values: history.map((h) => h.p95Ms) },
            { key: "p50", label: "P50", color: "#10b981", values: history.map((h) => h.p50Ms) }
          ]}
        />
        <AreaTelemetryChart
          title="Search & Corpus Scale Trend"
          subtitle="Cumulative indexed documents vs executed queries"
          labels={history.map((h) => h.label)}
          series={[
            {
              key: "docs",
              label: "Indexed Docs",
              color: "#38bdf8",
              values: history.map((h) => h.totalIndexedDocs)
            },
            {
              key: "queries",
              label: "Queries",
              color: "#a78bfa",
              values: history.map((h) => h.totalQueries)
            }
          ]}
        />
      </div>

      <div className="grid gap-5 lg:grid-cols-2">
        <HorizontalBarChart
          title="Crawl Frontier Lifecycle Breakdown"
          items={frontierBars}
          emptyMessage="Connect Crawler Coordinator (:8081) to observe crawl frontier states."
        />
        <HorizontalBarChart
          title="Query Ranking Profile Mix"
          items={profileBars}
          emptyMessage="Execute queries to observe ranking profile usage."
        />
      </div>
    </div>
  );
}

export function ServiceHealthModule({ snapshot }: { snapshot: StudioTelemetrySnapshot | null }) {
  const services = snapshot?.services ?? [];
  const reconciliations = snapshot?.cluster?.recentReconciliations ?? [];

  return (
    <div className="space-y-5">
      <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
        {services.map((svc) => {
          const isUp = svc.status === "UP";
          return (
            <div
              key={svc.id}
              className="rounded-2xl border p-4 space-y-2.5"
              style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
            >
              <div className="flex items-start justify-between gap-2">
                <div>
                  <h3 className="text-sm font-semibold">{svc.name}</h3>
                  <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                    {svc.role} · Port {svc.port}
                  </p>
                </div>
                <span
                  className="inline-flex items-center gap-1 rounded-lg px-2.5 py-1 font-mono-telemetry text-[11px] font-semibold"
                  style={{
                    backgroundColor: isUp ? "rgba(16, 185, 129, 0.14)" : "rgba(239, 68, 68, 0.14)",
                    color: isUp ? "var(--studio-emerald)" : "var(--studio-crimson)"
                  }}
                >
                  {isUp ? <Cpu className="h-3 w-3" /> : <ServerCrash className="h-3 w-3" />}
                  {svc.status}
                </span>
              </div>

              <p className="truncate text-xs" style={{ color: "var(--studio-ink-muted)" }} title={svc.details}>
                {svc.details}
              </p>

              <div className="flex items-center justify-between border-t pt-2.5 font-mono-telemetry text-[11px] tabular-nums-metric" style={{ borderColor: "var(--studio-border)", color: "var(--studio-ink-secondary)" }}>
                <span>Latency: {svc.responseTimeMs ?? "—"} ms</span>
                <span>JVM Heap: {svc.jvmMemoryUsedMb !== null ? `${svc.jvmMemoryUsedMb} MB` : "—"}</span>
              </div>
            </div>
          );
        })}
      </div>

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Recent Cluster Reconciliation Audit Log</h2>
        </div>

        {reconciliations.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No replica failovers or catch-up reconciliation events logged.
          </div>
        ) : (
          <table className="w-full text-left text-xs">
            <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
              <tr>
                <th className="px-4 py-2.5 font-medium">Action</th>
                <th className="px-4 py-2.5 font-medium">Shard</th>
                <th className="px-4 py-2.5 font-medium">Replica</th>
                <th className="px-4 py-2.5 font-medium">Details</th>
                <th className="px-4 py-2.5 font-medium">Timestamp</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
              {reconciliations.map((rec) => (
                <tr key={rec.id}>
                  <td className="px-4 py-3 font-mono-telemetry font-medium">{rec.action}</td>
                  <td className="px-4 py-3 font-mono-telemetry">S{rec.shardId}</td>
                  <td className="px-4 py-3 font-mono-telemetry">{rec.replicaId ?? "—"}</td>
                  <td className="px-4 py-3" style={{ color: "var(--studio-ink-secondary)" }}>
                    {rec.details ?? "—"}
                  </td>
                  <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                    {rec.createdAt ? new Date(rec.createdAt).toLocaleString() : "—"}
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
