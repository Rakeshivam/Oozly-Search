"use client";

import React, { useState } from "react";
import {
  canPerformOperatorActions,
  flushIndexingShard,
  StudioApiError,
  triggerShardReconcile
} from "@/lib/studio-client";
import type {
  ClusterOverview,
  ServiceHealthItem,
  StudioRole,
  TelemetryHistoryPoint
} from "@/lib/types";
import { AreaTelemetryChart } from "../TelemetryCharts";
import { SubsystemOfflineBanner } from "./CrawlerModules";
import {
  DistributionCard,
  FigmaIcon,
  MetricCard,
  StatusPill,
  StudioTableCard,
  StudioTableHeading
} from "../StudioPrimitives";

interface IndexClusterModuleProps {
  cluster: ClusterOverview | null;
  services: ServiceHealthItem[];
  history: TelemetryHistoryPoint[];
  role: StudioRole;
  errorMessage?: string;
  onRefresh: () => void;
}

export function IndexGenerationsModule({
  cluster,
  errorMessage,
  onRefresh,
  history
}: IndexClusterModuleProps) {
  const generations = cluster?.recentGenerations ?? [];
  const committedEntries = Object.entries(
    cluster?.committedGenerationsByShard ?? { "0": 0, "1": 0, "2": 0 }
  );
  const committedValues = Object.values(cluster?.committedGenerationsByShard ?? {});
  const currentGeneration =
    committedValues.length > 0 ? Math.max(...committedValues) : null;
  const totalLiveDocs = (cluster?.latestManifests ?? []).reduce(
    (sum, manifest) => sum + manifest.totalLiveDocs,
    0
  );
  const latestPublish = (cluster?.latestManifests ?? [])
    .map((manifest) => manifest.publishedAt)
    .filter(Boolean)
    .sort((a, b) => new Date(b).getTime() - new Date(a).getTime())[0];
  const generationHistory = history.filter(
    (point) => point.manifestGeneration !== null
  );

  const shardDistRows = committedEntries.map(([shardId]) => {
    const manifest = cluster?.latestManifests.find((m) => String(m.shardId) === shardId);
    const docs = manifest?.totalLiveDocs ?? 0;
    const share = totalLiveDocs > 0 ? Math.round((docs / totalLiveDocs) * 100) : 0;
    return {
      label: `Shard ${shardId}`,
      value: `${docs.toLocaleString()} (${share}%)`
    };
  });

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Current generation"
          value={currentGeneration === null ? "—" : `v${currentGeneration}`}
          detail={
            latestPublish
              ? `published ${new Date(latestPublish).toLocaleTimeString([], { hour12: false, hour: "2-digit", minute: "2-digit" })}`
              : "no publish yet"
          }
          icon="imgKpiIconCurrentGeneration"
          tone="green"
        />
        <MetricCard
          label="Indexed docs"
          value={totalLiveDocs.toLocaleString()}
          detail={`${cluster?.latestManifests.length ?? 0} shards`}
          icon="imgKpiIconIndexedDocs"
          tone="blue"
        />
        <MetricCard
          label="Last build"
          value={
            latestPublish
              ? new Date(latestPublish).toLocaleTimeString([], { hour12: false, hour: "2-digit", minute: "2-digit" })
              : "—"
          }
          detail={latestPublish ? new Date(latestPublish).toLocaleDateString() : "no build recorded"}
          icon="imgKpiIconLastBuild"
          tone="green"
        />
        <MetricCard
          label="Manifests"
          value={`${cluster?.latestManifests.length ?? 0} / ${committedEntries.length || 3}`}
          detail="verified"
          icon="imgKpiIconManifests"
          tone="green"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Generation history"
          subtitle="Highest committed manifest generation"
          labels={generationHistory.map((point) => point.label)}
          series={[
            {
              key: "manifest-generation",
              label: "Generation history",
              color: "#1a73e8",
              values: generationHistory.map((point) => point.manifestGeneration ?? 0)
            }
          ]}
          emptyMessage="No committed generation history is available yet."
        />
        <DistributionCard
          title="Documents per shard"
          subtitle="Current distribution"
          rows={shardDistRows}
        />
      </div>

      <div className="grid gap-[10px] sm:grid-cols-3">
        {committedEntries.map(([shardId, gen]) => {
          const latest = cluster?.latestManifests.find((m) => String(m.shardId) === shardId);
          return (
            <div
              key={shardId}
              className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
              style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
            >
              <h3 className="text-[13px] font-semibold leading-none text-[#0f172a]">
                Shard {shardId}
              </h3>
              <StatusPill className="w-fit rounded-[10px] p-[5px] text-[9px] leading-none" tone="green">
                v{gen} · READY
              </StatusPill>
              <p className="font-mono-telemetry text-[15px] font-semibold leading-none text-[#0f172a] tabular-nums-metric">
                {latest ? `${latest.totalLiveDocs.toLocaleString()} docs` : "0 docs"}
              </p>
              <p className="truncate font-mono-telemetry text-[9px] leading-none text-[#475569]">
                manifest · {latest?.segments?.[0]?.segmentId ?? `shard-${shardId}.json`}
              </p>
            </div>
          );
        })}
      </div>

      <StudioTableCard
        title="Generation manifests"
        empty={generations.length === 0}
        emptyMessage="No published shard manifest generations found yet."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconGeneration">GENERATION</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconShards">SHARDS</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconDocuments">DOCUMENTS</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconCreated">CREATED</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconStatus">STATUS</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {generations.map((g, idx) => (
              <tr key={`${g.shardId}-${g.generation}-${idx}`}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  v{g.generation}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  Shard {g.shardId} ({g.segments.length} seg)
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {g.totalLiveDocs.toLocaleString()}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {new Date(g.publishedAt).toLocaleTimeString([], { hour12: false })}
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {g.generation === currentGeneration ? "CURRENT" : "READY"}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function IndexShardsModule({
  cluster,
  role,
  errorMessage,
  onRefresh,
  history
}: IndexClusterModuleProps) {
  const [busyShard, setBusyShard] = useState<number | null>(null);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const allowed = canPerformOperatorActions(role);

  const shardIds = Array.from(
    new Set([
      ...Object.keys(cluster?.committedGenerationsByShard ?? {}).map(Number),
      ...(cluster?.replicas.map((r) => r.shardId) ?? []),
      0,
      1,
      2
    ])
  ).sort((a, b) => a - b);

  const lagForShard = (shardId: number) => {
    const replicas = (cluster?.replicas ?? []).filter((replica) => replica.shardId === shardId);
    if (replicas.length === 0) return null;
    const committed = cluster?.committedGenerationsByShard[String(shardId)] ?? 0;
    const oldestGeneration = Math.min(...replicas.map((replica) => replica.loadedGeneration));
    return Math.max(0, committed - oldestGeneration);
  };
  const shardLag = [lagForShard(0), lagForShard(1), lagForShard(2)];
  const lagHistory = history.filter(
    (point) =>
      point.shard0Lag !== null &&
      point.shard1Lag !== null &&
      point.shard2Lag !== null
  );
  const replicas = cluster?.replicas ?? [];
  const healthyReplicas = replicas.filter((replica) => replica.status === "HEALTHY").length;
  const targetReconcileShard =
    shardIds.find((sid) => {
      const lag = lagForShard(sid);
      const shardReps = replicas.filter((r) => r.shardId === sid);
      return (lag !== null && lag > 0) || shardReps.some((r) => r.status !== "HEALTHY");
    }) ?? shardIds[0] ?? 0;

  const handleReconcile = async (shardId: number) => {
    if (!allowed) return;
    setBusyShard(shardId);
    setStatusMsg(null);
    try {
      await triggerShardReconcile(shardId, "studio-manual-reconcile");
      setStatusMsg(`Reconciliation queued for Shard ${shardId}.`);
      onRefresh();
    } catch (err) {
      setStatusMsg(err instanceof StudioApiError ? err.message : "Reconcile request failed.");
    } finally {
      setBusyShard(null);
    }
  };

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Healthy replicas"
          value={`${healthyReplicas} / ${replicas.length}`}
          detail={healthyReplicas === replicas.length ? "all healthy" : "one catching up"}
          icon="imgKpiIconHealthyReplicas"
          tone={healthyReplicas === replicas.length ? "green" : "amber"}
        />
        {[0, 1, 2].map((shardId) => (
          <MetricCard
            key={shardId}
            label={`Shard ${shardId} lag`}
            value={shardLag[shardId] === null ? "—" : `${shardLag[shardId]}`}
            detail={shardLag[shardId] === null ? "no replica data" : "generations behind"}
            icon={
              shardId === 0
                ? "imgKpiIconShard0Lag"
                : shardId === 1
                  ? "imgKpiIconShard1Lag"
                  : "imgKpiIconShard2Lag"
            }
            tone={shardLag[shardId] === 0 ? "green" : shardLag[shardId] === null ? "neutral" : "red"}
          />
        ))}
      </div>

      {/* Mobile Shard Stack (matches Figma 3:3507 Index Shards · Mobile) */}
      <div className="space-y-[9px] lg:hidden">
        {shardIds.map((sid) => {
          const shardReps = replicas.filter((r) => r.shardId === sid);
          const lag = lagForShard(sid);
          const healthy = shardReps.every((r) => r.status === "HEALTHY") && (lag === null || lag === 0);
          return (
            <div
              key={sid}
              className="flex flex-col gap-[7px] rounded-[9px] border border-[#e2e8f0] bg-white p-[12px]"
            >
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-[12px] font-semibold text-[#0f172a]">Shard {sid}</h3>
                <StatusPill className="rounded-[10px] p-[5px] text-[9px] leading-none" tone={healthy ? "green" : "red"}>
                  {healthy ? "HEALTHY" : "UNHEALTHY"}
                </StatusPill>
              </div>
              <p className="text-[10px] text-[#475569]">
                Primary and replica · {lag ?? 0} gen lag
              </p>
              <button
                type="button"
                disabled={!allowed || busyShard === sid}
                onClick={() => handleReconcile(sid)}
                className="inline-flex h-[40px] w-full items-center justify-center gap-[6px] rounded-[6px] bg-[#1a73e8] px-3 text-[11px] font-semibold text-white disabled:opacity-40"
              >
                <FigmaIcon
                  name="imgRefreshButtonActionIcon"
                  size={14}
                  className={`brightness-0 invert ${busyShard === sid ? "animate-spin" : ""}`}
                />
                {busyShard === sid ? "Reconciling…" : "Catch-Up Reconcile"}
              </button>
            </div>
          );
        })}
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Replica catch-up"
          subtitle="Difference between committed and loaded generations"
          labels={lagHistory.map((point) => point.label)}
          series={[
            { key: "shard-0", label: "Shard 0", color: "#1a73e8", values: lagHistory.map((point) => point.shard0Lag ?? 0) },
            { key: "shard-1", label: "Shard 1", color: "#059669", values: lagHistory.map((point) => point.shard1Lag ?? 0) },
            { key: "shard-2", label: "Shard 2", color: "#d97706", values: lagHistory.map((point) => point.shard2Lag ?? 0) }
          ]}
          emptyMessage="Replica generation history is not available yet."
        />

        <section
          className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <div>
            <h3 className="text-[13px] font-semibold leading-none text-[#0f172a]">
              Shard document balance
            </h3>
            <p className="mt-1.5 text-[10px] leading-none text-[#475569]">Current distribution</p>
          </div>

          <div className="space-y-2.5">
            {shardIds.map((sid) => {
              const shardReps = replicas.filter((r) => r.shardId === sid);
              const lag = lagForShard(sid);
              const healthy = shardReps.every((r) => r.status === "HEALTHY") && (lag === null || lag === 0);
              const color = healthy ? "var(--studio-emerald)" : "var(--studio-crimson)";
              const widthPct = healthy ? 98 : 60;
              return (
                <div key={sid} className="space-y-1.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[10px] font-medium text-[#0f172a]">Shard {sid}</span>
                    <StatusPill
                      className="rounded-[10px] p-[5px] text-[9px] leading-none"
                      tone={healthy ? "green" : "red"}
                    >
                      {healthy ? "HEALTHY" : "UNHEALTHY"}
                    </StatusPill>
                  </div>
                  <div className="h-[5px] w-full max-w-[140px] overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                    <div
                      className="h-full rounded-[3px]"
                      style={{ width: `${widthPct}%`, backgroundColor: color }}
                    />
                  </div>
                </div>
              );
            })}
          </div>

          <div className="mt-1 flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={!allowed || busyShard === targetReconcileShard}
              onClick={() => handleReconcile(targetReconcileShard)}
              className="inline-flex items-center gap-[4px] rounded-[5px] bg-[#1a73e8] p-[7px] text-[9px] font-semibold leading-none text-white hover:bg-[#1765cc] disabled:opacity-40"
            >
              <FigmaIcon
                name="imgRefreshButtonActionIcon"
                size={13}
                className={`brightness-0 invert ${busyShard !== null ? "animate-spin" : ""}`}
              />
              {busyShard !== null ? "Reconciling…" : "Catch-Up Reconcile"}
            </button>
            {!allowed && (
              <span className="inline-flex items-center gap-1 text-[10px] text-[#d97706]">
                <FigmaIcon name="imgRbacLockIcon" size={12} />
                Requires OPERATOR/ADMIN
              </span>
            )}
          </div>
        </section>
      </div>

      {statusMsg && (
        <div
          className="rounded-[7px] border px-3 py-2 text-[11px]"
          style={{
            backgroundColor: "var(--studio-surface)",
            borderColor: "var(--studio-border)",
            color: "var(--studio-accent)"
          }}
        >
          {statusMsg}
        </div>
      )}

      <StudioTableCard
        title="Replica details"
        empty={replicas.length === 0}
        emptyMessage="No registered replicas found across logical shards."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconShard">SHARD</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconPrimary">COMMITTED</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconPrimary">REPLICA</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconLag">LAG</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconLastSync">STATUS</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {replicas.map((rep) => {
              const committedGen = cluster?.committedGenerationsByShard[String(rep.shardId)] ?? 0;
              const lag = Math.max(0, committedGen - rep.loadedGeneration);
              return (
                <tr key={rep.replicaId}>
                  <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">{rep.shardId}</td>
                  <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">v{committedGen}</td>
                  <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                    {rep.replicaId} (v{rep.loadedGeneration})
                  </td>
                  <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{lag} gen</td>
                  <td
                    className="px-2.5 py-[6px] pr-0 font-mono-telemetry"
                    style={{
                      color: rep.status === "HEALTHY" ? "#059669" : "#dc2626"
                    }}
                  >
                    {rep.status}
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

export function IndexSegmentsModule({
  cluster,
  history,
  role,
  errorMessage,
  onRefresh
}: IndexClusterModuleProps) {
  const [flushingShard, setFlushingShard] = useState<number | null>(null);
  const [flushNotice, setFlushNotice] = useState<string | null>(null);
  const allowed = canPerformOperatorActions(role);

  const segmentRows = (cluster?.latestManifests ?? []).flatMap((m) =>
    m.segments.map((seg) => ({
      shardId: m.shardId,
      generation: m.generation,
      segmentId: seg.segmentId,
      docCount: seg.docCount,
      minioPrefix: seg.minioPrefix
    }))
  );

  const totalSegmentDocs = segmentRows.reduce((sum, row) => sum + row.docCount, 0);
  const averageSegmentDocs =
    segmentRows.length > 0 ? Math.round(totalSegmentDocs / segmentRows.length) : 0;

  const shardDocsRows = [0, 1, 2].map((sid) => {
    const docs = segmentRows
      .filter((row) => row.shardId === sid)
      .reduce((sum, row) => sum + row.docCount, 0);
    const pct = totalSegmentDocs > 0 ? Math.round((docs / totalSegmentDocs) * 100) : 0;
    return {
      sid,
      docs,
      pct
    };
  });

  const handleFlush = async (shardId: number) => {
    if (!allowed) return;
    setFlushingShard(shardId);
    setFlushNotice(null);
    try {
      const res = await flushIndexingShard(shardId);
      setFlushNotice(
        res.flushed
          ? `Flushed Shard ${shardId} -> published immutable segment ${res.segmentId}.`
          : `Shard ${shardId} buffer had 0 pending documents.`
      );
      onRefresh();
    } catch (err) {
      setFlushNotice(err instanceof StudioApiError ? err.message : "Segment flush failed.");
    } finally {
      setFlushingShard(null);
    }
  };

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Active segments"
          value={segmentRows.length.toLocaleString()}
          detail={`${cluster?.latestManifests.length ?? 0} manifests`}
          icon="imgKpiIconActiveSegments"
          tone="blue"
        />
        <MetricCard
          label="Avg density"
          value={averageSegmentDocs.toLocaleString()}
          detail="docs per segment"
          icon="imgKpiIconAvgDensity"
          tone="green"
        />
        <MetricCard
          label="Flush queue"
          value="On demand"
          detail="per shard"
          icon="imgKpiIconFlushQueue"
          tone="amber"
        />
        <MetricCard
          label="Compaction"
          value="Idle"
          detail="ready"
          icon="imgKpiIconCompaction"
          tone="neutral"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Segment density"
          subtitle="Recent telemetry snapshots"
          labels={history.map((point) => point.label)}
          series={[
            {
              key: "docs",
              label: "Used",
              color: "#1a73e8",
              values: history.map((point) => point.totalIndexedDocs)
            }
          ]}
          emptyMessage="Waiting for segment telemetry…"
        />
        <DistributionCard
          title="Storage by shard"
          subtitle="Current distribution"
          rows={shardDocsRows.map((row) => ({
            label: `Shard ${row.sid}`,
            value: `${row.docs.toLocaleString()} docs (${row.pct}%)`
          }))}
        />
      </div>

      <section
        className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div>
          <h2 className="text-[13px] font-semibold leading-none text-[#0f172a]">
            Shard segment density
          </h2>
          <p className="mt-1.5 text-[10px] leading-none text-[#475569]">Flush operations</p>
        </div>

        <div className="space-y-2.5">
          {shardDocsRows.map(({ sid, pct }) => (
            <div
              key={sid}
              className="grid grid-cols-[minmax(60px,1fr)_minmax(90px,110px)_48px_auto] items-center gap-[7px]"
            >
              <span className="text-[10px] font-medium text-[#0f172a]">Shard {sid}</span>
              <div className="h-[5px] overflow-hidden rounded-[3px] bg-[#f1f5f9]">
                <div
                  className="h-full rounded-[3px] bg-[#1a73e8]"
                  style={{ width: `${Math.max(8, pct)}%` }}
                />
              </div>
              <span className="font-mono-telemetry text-[9px] text-[#475569] tabular-nums-metric">
                {pct}%
              </span>
              <button
                type="button"
                disabled={!allowed || flushingShard === sid}
                onClick={() => handleFlush(sid)}
                className="inline-flex items-center gap-[4px] rounded-[10px] bg-[#eff6ff] p-[5px] text-[9px] font-semibold leading-none text-[#1a73e8] hover:bg-[#dbeafe] disabled:opacity-40"
              >
                <FigmaIcon
                  name="imgRefreshButtonActionIcon"
                  size={13}
                  className={flushingShard === sid ? "animate-spin" : ""}
                />
                {flushingShard === sid ? `Flushing…` : `Flush Shard`}
              </button>
            </div>
          ))}
        </div>

        {flushNotice && (
          <div className="rounded-[7px] border border-[#e2e8f0] bg-[#f8fafc] px-3 py-2 text-[10px] text-[#059669]">
            {flushNotice}
          </div>
        )}
      </section>

      <StudioTableCard
        title="Index segments"
        empty={segmentRows.length === 0}
        emptyMessage="No published segments found across current shard manifests."
      >
        <table className="w-full min-w-[540px] text-left">
          <thead>
            <tr>
              <StudioTableHeading icon="imgHeaderIconSegment">SEGMENT</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconShard">SHARD</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconDocs">DOCS</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconSize">GEN</StudioTableHeading>
              <StudioTableHeading icon="imgHeaderIconCompaction">MINIO PREFIX</StudioTableHeading>
            </tr>
          </thead>
          <tbody className="text-[9px] tabular-nums-metric">
            {segmentRows.map((row) => (
              <tr key={`${row.shardId}-${row.segmentId}`}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">{row.segmentId}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">{row.shardId}</td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {row.docCount.toLocaleString()}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">v{row.generation}</td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {row.minioPrefix}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}

export function IndexingThroughputModule({
  cluster,
  services,
  history,
  errorMessage,
  onRefresh
}: IndexClusterModuleProps) {
  const labels = history.map((h) => h.label);
  const docsSeries = history.map((h) => h.totalIndexedDocs);
  const fetchedSeries = history.map((h) => h.fetchedPages);

  const pipelineServices = services.filter(
    (s) => s.id === "document-processor" || s.id === "indexing-worker" || s.id === "index-manager"
  );
  const totalLiveDocs = (cluster?.latestManifests ?? []).reduce((sum, m) => sum + m.totalLiveDocs, 0);
  const maxIndexLag = (cluster?.replicas ?? []).reduce((maxLag, replica) => {
    const committed = cluster?.committedGenerationsByShard[String(replica.shardId)] ?? 0;
    return Math.max(maxLag, committed - replica.loadedGeneration, 0);
  }, 0);
  const latestFetchedPages = history[history.length - 1]?.fetchedPages ?? 0;
  const recentEvents = (cluster?.recentReconciliations ?? []).slice(0, 4);

  return (
    <div className="space-y-[14px]">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-[10px] sm:grid-cols-2 xl:grid-cols-4">
        <MetricCard
          label="Indexed docs"
          value={totalLiveDocs.toLocaleString()}
          detail={`${cluster?.latestManifests.length ?? 0} shards`}
          icon="imgKpiIconIndexedDocs"
          tone="green"
        />
        <MetricCard
          label="Fetched URLs"
          value={latestFetchedPages.toLocaleString()}
          detail="SSE live"
          icon="imgKpiIconFetchedUrLs"
          tone="blue"
        />
        <MetricCard
          label="Index lag"
          value={`${maxIndexLag} gen`}
          detail="worst replica lag"
          icon="imgKpiIconIndexLag"
          tone={maxIndexLag === 0 ? "green" : "amber"}
        />
        <MetricCard
          label="Event stream"
          value={history.length > 0 ? "Connected" : "Idle"}
          detail={`${history.length} samples`}
          icon="imgKpiIconEventStream"
          tone="green"
        />
      </div>

      <div className="grid gap-[12px] lg:grid-cols-2">
        <AreaTelemetryChart
          title="Indexed vs fetched · live SSE"
          subtitle="SSE Live · recent telemetry"
          labels={labels}
          series={[
            { key: "indexed", label: "Indexed", color: "#1a73e8", values: docsSeries },
            { key: "fetched", label: "Fetched", color: "#059669", values: fetchedSeries }
          ]}
        />
        <DistributionCard
          title="Throughput by shard"
          subtitle="Pipeline service probes"
          rows={pipelineServices.map((svc) => ({
            label: svc.name,
            value: `${svc.status} · ${svc.responseTimeMs ?? "—"} ms`,
            tone: svc.status === "UP" ? "green" : "amber"
          }))}
        />
      </div>

      <StudioTableCard
        title="Recent query and event log"
        empty={recentEvents.length === 0}
        emptyMessage="No recent indexing or reconciliation events recorded."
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
            {recentEvents.map((entry) => (
              <tr key={entry.id}>
                <td className="px-2.5 py-[6px] pl-0 font-medium text-[#0f172a]">
                  {entry.createdAt
                    ? new Date(entry.createdAt).toLocaleTimeString([], { hour12: false })
                    : "—"}
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {entry.action} (Shard {entry.shardId})
                </td>
                <td className="px-2.5 py-[6px] font-mono-telemetry text-[#475569]">
                  {entry.replicaId ?? "svc-indexer"}
                </td>
                <td className="px-2.5 py-[6px] pr-0 font-mono-telemetry text-[#475569]">
                  {entry.details ?? "SUCCESS"}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </StudioTableCard>
    </div>
  );
}
