"use client";

import React from "react";
import type {
  StudioTelemetrySnapshot,
  TelemetryHistoryPoint
} from "@/lib/types";
import { AreaTelemetryChart } from "../TelemetryCharts";
import { FigmaIcon, MetricCard, StatusPill, StudioTableCard, StudioTableHeading } from "../StudioPrimitives";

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
  const p50 = snapshot?.analytics?.latency.p50Ms ?? 0;
  const pendingUrls = snapshot?.crawler?.statusCounts?.PENDING ?? totalQueued;
  const recentAudit = (snapshot?.cluster?.recentReconciliations ?? []).slice(0, 4);
  const services = snapshot?.services ?? [];
  const latestGen = Math.max(
    0,
    ...Object.values(snapshot?.cluster?.committedGenerationsByShard ?? { "0": 0 })
  );
  const formatCompact = (value: number) =>
    new Intl.NumberFormat(undefined, { notation: "compact", maximumFractionDigits: 2 }).format(value);

  return (
    <div className="space-y-[14px]">
      {snapshot && snapshot.errors.length > 0 && (
        <div
          className="rounded-[7px] border px-[12px] py-[9px] text-[11px]"
          style={{
            backgroundColor: "#fffbeb",
            borderColor: "#fde68a",
            color: "#92400e"
          }}
        >
          <p className="font-medium">
            Degraded: {snapshot.errors.map((e) => `${e.subsystem} (${e.message})`).join(" · ")}
          </p>
        </div>
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Indexed Docs"
          value={formatCompact(totalLiveDocs)}
          detail={
            latestGen > 0
              ? `v${latestGen} · ${snapshot?.cluster?.latestManifests.length ?? 0} shards`
              : `${snapshot?.cluster?.latestManifests.length ?? 0} active shards`
          }
          icon="imgKpiIconIndexedDocs"
          tone="green"
          onClick={() => onSelectModule("index-segments")}
        />
        <MetricCard
          label="Frontier URLs"
          value={totalQueued.toLocaleString()}
          detail={`${pendingUrls.toLocaleString()} pending`}
          icon="imgKpiIconFrontierUrLs"
          tone="blue"
          onClick={() => onSelectModule("crawl-frontier")}
        />
        <MetricCard
          label="Search P95"
          value={`${p95.toFixed(1)} ms`}
          detail={`P50 ${p50.toFixed(1)} ms`}
          icon="imgKpiIconSearchP95"
          tone="green"
          onClick={() => onSelectModule("query-latency")}
        />
        <MetricCard
          label="Services UP"
          value={`${upServices} / ${totalServices}`}
          detail={upServices === totalServices && totalServices > 0 ? "All healthy" : "Check service health"}
          icon="imgKpiIconServicesUp"
          tone={upServices === totalServices && totalServices > 0 ? "green" : "amber"}
          onClick={() => onSelectModule("service-health")}
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Search latency · P50 / P95"
          subtitle="Recent telemetry snapshots"
          labels={history.map((h) => h.label)}
          unit=" ms"
          series={[
            { key: "p50", label: "P50", color: "#1a73e8", values: history.map((h) => h.p50Ms) },
            { key: "p95", label: "P95", color: "#059669", values: history.map((h) => h.p95Ms) }
          ]}
        />
        <AreaTelemetryChart
          title="Corpus activity"
          subtitle="Current distribution & indexed docs"
          labels={history.map((h) => h.label)}
          series={[
            {
              key: "docs",
              label: "Total docs",
              color: "#1a73e8",
              values: history.map((h) => h.totalIndexedDocs)
            },
            {
              key: "growth",
              label: "Queries",
              color: "#059669",
              values: history.map((h) => h.totalQueries)
            }
          ]}
          footer={
            <div className="space-y-1.5 border-t border-[#f1f5f9] pt-2 text-[9px]">
              <div className="grid grid-cols-2 gap-[6px]">
                <span className="text-[#475569]">Total Docs</span>
                <span className="font-mono-telemetry text-[10px] font-semibold text-[#0f172a]">
                  {formatCompact(totalLiveDocs)}
                </span>
              </div>
              <div className="grid grid-cols-2 gap-[6px]">
                <span className="text-[#475569]">Active generation</span>
                <span className="font-mono-telemetry text-[10px] font-semibold text-[#059669]">
                  {latestGen > 0 ? `v${latestGen}` : "—"} · {snapshot?.cluster?.latestManifests.length ?? 0} shards
                </span>
              </div>
            </div>
          }
        />
      </div>

      <StudioTableCard
        title="Recent audit log"
        empty={recentAudit.length === 0}
        emptyMessage="No shard reconciliation events have been recorded recently."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconTime">TIME</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconEvent">EVENT</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconActor">ACTOR</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconResult">RESULT</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {recentAudit.map((entry) => (
              <tr
                key={entry.id}
                onClick={() => onSelectModule("index-shards")}
                className="cursor-pointer transition-colors hover:bg-[#f8fafc]"
                title="Inspect Index Shards & Replicas"
              >
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  {entry.createdAt
                    ? new Date(entry.createdAt).toLocaleTimeString([], {
                        hour12: false,
                        hour: "2-digit",
                        minute: "2-digit",
                        second: "2-digit"
                      })
                    : "—"}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {entry.action} (Shard {entry.shardId})
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {entry.replicaId ?? "system"}
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {entry.details ? entry.details : "SUCCESS"}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>

      <section
        className="flex flex-col gap-[8px] rounded-[9px] border p-[14px]"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        aria-labelledby="service-status-heading"
      >
        <h2 id="service-status-heading" className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">
          Service status
        </h2>
        {services.length === 0 ? (
          <p className="text-[10px] text-[var(--studio-ink-muted)]">No service health checks are available.</p>
        ) : (
          <ul className="space-y-[8px]">
            {services.map((service) => {
              const healthy = service.status === "UP";
              const degraded = service.status === "DEGRADED";
              const color = healthy
                ? "var(--studio-emerald)"
                : degraded
                  ? "var(--studio-amber)"
                  : "var(--studio-crimson)";
              const widthPct = healthy ? 100 : degraded ? 62 : 25;
              return (
                <li
                  key={service.id}
                  onClick={() => onSelectModule("service-health")}
                  className="grid cursor-pointer grid-cols-[minmax(110px,1fr)_minmax(120px,1.5fr)_minmax(60px,1fr)] items-center gap-[8px] rounded-[5px] px-1 py-0.5 text-[10px] transition-colors hover:bg-[#f8fafc]"
                  title="Inspect in Service Health"
                >
                  <span className="truncate font-medium text-[#475569]">{service.name}</span>
                  <span className="h-[5px] overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                    <span
                      className="block h-full rounded-[3px]"
                      style={{ width: `${widthPct}%`, backgroundColor: color }}
                    />
                  </span>
                  <span className="font-semibold tabular-nums-metric" style={{ color }}>
                    {service.status}
                  </span>
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}

export function ServiceHealthModule({
  snapshot,
  history,
  onRefresh
}: {
  snapshot: StudioTelemetrySnapshot | null;
  history: TelemetryHistoryPoint[];
  onRefresh: () => void;
}) {
  const services = snapshot?.services ?? [];
  const reconciliations = snapshot?.cluster?.recentReconciliations ?? [];
  const healthyCount = services.filter((service) => service.status === "UP").length;
  const degradedCount = services.length - healthyCount;
  const medianOf = (values: number[]) => {
    if (values.length === 0) return null;
    const sorted = [...values].sort((a, b) => a - b);
    const middle = Math.floor(sorted.length / 2);
    return sorted.length % 2 === 0
      ? (sorted[middle - 1] + sorted[middle]) / 2
      : sorted[middle];
  };
  const probeMedian = medianOf(
    services.flatMap((service) => (service.responseTimeMs === null ? [] : [service.responseTimeMs]))
  );
  const heapMedian = medianOf(
    services.flatMap((service) => (service.jvmMemoryUsedMb === null ? [] : [service.jvmMemoryUsedMb]))
  );
  const probeHistory = history.filter(
    (point) => point.probeP50Ms !== null && point.probeP95Ms !== null
  );

  return (
    <div className="space-y-[14px]">
      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Healthy"
          value={healthyCount.toLocaleString()}
          detail={`of ${services.length} services`}
          icon="imgKpiIconHealthy"
          tone="green"
        />
        <MetricCard
          label="Degraded"
          value={degradedCount.toLocaleString()}
          detail={degradedCount > 0 ? "Needs attention" : "All clear"}
          icon="imgKpiIconDegraded"
          tone={degradedCount > 0 ? "amber" : "green"}
        />
        <MetricCard
          label="Probe median"
          value={probeMedian === null ? "—" : `${probeMedian.toFixed(1)} ms`}
          detail="Current service probes"
          icon="imgKpiIconProbeMedian"
          tone="blue"
        />
        <MetricCard
          label="Heap median"
          value={heapMedian === null ? "—" : `${Math.round(heapMedian)} MB`}
          detail="JVM memory in use"
          icon="imgKpiIconHeapMedian"
          tone="blue"
        />
      </div>

      <AreaTelemetryChart
        title="Probe duration"
        subtitle="Recent service health snapshots"
        labels={probeHistory.map((point) => point.label)}
        series={[
          {
            key: "probe-p50",
            label: "P50",
            color: "#1a73e8",
            values: probeHistory.map((point) => point.probeP50Ms ?? 0)
          },
          {
            key: "probe-p95",
            label: "P95",
            color: "#059669",
            values: probeHistory.map((point) => point.probeP95Ms ?? 0)
          }
        ]}
        unit=" ms"
        emptyMessage="No service probe measurements are available yet."
      />

      <div className="grid gap-[8px] sm:grid-cols-2 xl:grid-cols-3">
        {services.map((svc) => {
          const healthy = svc.status === "UP";
          const tone = healthy ? "green" : svc.status === "DEGRADED" ? "amber" : "red";
          const barColor = healthy
            ? "var(--studio-emerald)"
            : svc.status === "DEGRADED"
              ? "var(--studio-amber)"
              : "var(--studio-crimson)";
          const heapBarPct =
            svc.jvmMemoryUsedMb !== null
              ? Math.min(100, Math.max(8, Math.round((svc.jvmMemoryUsedMb / 512) * 100)))
              : healthy
                ? 44
                : 72;

          return (
            <div
              key={svc.id}
              className="flex flex-col gap-[7px] rounded-[8px] border p-[11px]"
              style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
            >
              <h3 className="text-[10px] font-semibold leading-none text-[var(--studio-ink)]">
                {svc.name}
              </h3>
              <StatusPill
                className="w-fit rounded-[9px] p-[5px] text-[9px] leading-none"
                tone={tone}
              >
                {healthy ? "HEALTHY" : svc.status}
              </StatusPill>
              <p className="text-[9px] leading-none text-[var(--studio-ink-secondary)]">
                Port {svc.port}
              </p>
              <p className="text-[10px] font-medium leading-none text-[var(--studio-ink)] tabular-nums-metric">
                Probe {svc.responseTimeMs === null ? "—" : `${svc.responseTimeMs} ms`}
              </p>
              <div className="flex items-center justify-between gap-2 text-[9px] leading-none">
                <span className="text-[var(--studio-ink-secondary)]">JVM heap</span>
                <span className="font-medium text-[var(--studio-ink)] tabular-nums-metric">
                  {svc.jvmMemoryUsedMb === null ? "—" : `${svc.jvmMemoryUsedMb} MB`}
                </span>
              </div>
              <div className="h-[5px] w-full overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                <div
                  className="h-full rounded-[3px]"
                  style={{ width: `${heapBarPct}%`, backgroundColor: barColor }}
                />
              </div>
              {!healthy && (
                <button
                  type="button"
                  onClick={() => void onRefresh()}
                  className="inline-flex w-fit items-center gap-[5px] rounded-[5px] bg-[#eff6ff] p-[5px] text-[9px] font-semibold leading-none text-[var(--studio-accent)]"
                >
                  <FigmaIcon name="imgRetryIcon" size={14} />
                  Retry probe
                </button>
              )}
            </div>
          );
        })}
      </div>

      <StudioTableCard
        title="Recent audit log"
        empty={reconciliations.length === 0}
        emptyMessage="No replica failovers or catch-up reconciliation events logged."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconTime">TIME</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconEvent">EVENT</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconActor">ACTOR</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconResult">RESULT</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {reconciliations.slice(0, 4).map((rec) => (
              <tr key={rec.id}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  {rec.createdAt
                    ? new Date(rec.createdAt).toLocaleTimeString([], {
                        hour12: false,
                        hour: "2-digit",
                        minute: "2-digit",
                        second: "2-digit"
                      })
                    : "—"}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{rec.action}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {rec.replicaId ?? "system"}
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {rec.details ?? `Shard ${rec.shardId} · SUCCESS`}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}
