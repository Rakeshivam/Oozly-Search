"use client";

import React, { useState } from "react";
import { AlertTriangle, CheckCircle2, Database, GitCommit, HardDrive, Lock, RefreshCw } from "lucide-react";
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
import { AreaTelemetryChart, HorizontalBarChart } from "../TelemetryCharts";
import { SubsystemOfflineBanner } from "./CrawlerModules";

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
  onRefresh
}: IndexClusterModuleProps) {
  const generations = cluster?.recentGenerations ?? [];

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="grid gap-4 sm:grid-cols-3">
        {Object.entries(cluster?.committedGenerationsByShard ?? { "0": 0, "1": 0, "2": 0 }).map(
          ([shardId, gen]) => {
            const latest = cluster?.latestManifests.find((m) => String(m.shardId) === shardId);
            return (
              <div
                key={shardId}
                className="rounded-2xl border p-4"
                style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
              >
                <div className="flex items-center justify-between text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                  <span>Shard {shardId} Committed Generation</span>
                  <GitCommit className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
                </div>
                <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
                  gen v{gen}
                </p>
                <p className="mt-1 text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                  {latest
                    ? `${latest.totalLiveDocs.toLocaleString()} live docs · ${latest.segments.length} segments`
                    : "No manifest committed yet"}
                </p>
              </div>
            );
          }
        )}
      </div>

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Immutable Manifest Generation Log</h2>
        </div>

        {generations.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No published shard manifest generations found yet.
          </div>
        ) : (
          <table className="w-full text-left text-xs">
            <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
              <tr>
                <th className="px-4 py-2.5 font-medium">Shard</th>
                <th className="px-4 py-2.5 font-medium">Generation</th>
                <th className="px-4 py-2.5 font-medium">Segments</th>
                <th className="px-4 py-2.5 font-medium">Live Docs</th>
                <th className="px-4 py-2.5 font-medium">Published At</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
              {generations.map((g) => (
                <tr key={`${g.shardId}-${g.generation}`}>
                  <td className="px-4 py-3 font-mono-telemetry">Shard {g.shardId}</td>
                  <td className="px-4 py-3 font-mono-telemetry font-semibold" style={{ color: "var(--studio-accent)" }}>
                    v{g.generation}
                  </td>
                  <td className="px-4 py-3 font-mono-telemetry">{g.segments.length}</td>
                  <td className="px-4 py-3 font-mono-telemetry">{g.totalLiveDocs.toLocaleString()}</td>
                  <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                    {new Date(g.publishedAt).toLocaleString()}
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

export function IndexShardsModule({
  cluster,
  role,
  errorMessage,
  onRefresh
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
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
          Logical shard partitioning (`docId hash % 3`) with active replica catch-up status.
        </p>
        {!allowed && (
          <span
            className="inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-[11px]"
            style={{ borderColor: "var(--studio-border-strong)", color: "var(--studio-amber)" }}
          >
            <Lock className="h-3 w-3" />
            Reconciliation requires OPERATOR/ADMIN
          </span>
        )}
      </div>

      {statusMsg && (
        <div
          className="rounded-xl border px-4 py-2.5 text-xs"
          style={{
            backgroundColor: "var(--studio-surface)",
            borderColor: "var(--studio-border-strong)",
            color: "var(--studio-accent)"
          }}
        >
          {statusMsg}
        </div>
      )}

      <div className="grid gap-4 lg:grid-cols-3">
        {shardIds.map((sid) => {
          const committedGen = cluster?.committedGenerationsByShard[String(sid)] ?? 0;
          const replicas = (cluster?.replicas ?? []).filter((r) => r.shardId === sid);
          const manifest = cluster?.latestManifests.find((m) => m.shardId === sid);

          return (
            <div
              key={sid}
              className="rounded-2xl border p-4 space-y-3"
              style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
            >
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-2">
                  <Database className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
                  <h3 className="text-sm font-semibold">Shard {sid}</h3>
                </div>
                <span className="font-mono-telemetry text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                  committed v{committedGen}
                </span>
              </div>

              <div className="text-xs tabular-nums-metric" style={{ color: "var(--studio-ink-secondary)" }}>
                {manifest ? `${manifest.totalLiveDocs.toLocaleString()} docs · ${manifest.segments.length} segments` : "0 docs committed"}
              </div>

              <div className="space-y-2">
                {replicas.length === 0 ? (
                  <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
                    No registered replicas for Shard {sid}.
                  </p>
                ) : (
                  replicas.map((rep) => {
                    const lagging = rep.loadedGeneration < committedGen;
                    const healthy = rep.status === "HEALTHY";
                    return (
                      <div
                        key={rep.replicaId}
                        className="rounded-xl border p-2.5 text-xs"
                        style={{
                          backgroundColor: "var(--studio-elevated)",
                          borderColor: "var(--studio-border)"
                        }}
                      >
                        <div className="flex items-center justify-between">
                          <span className="font-mono-telemetry font-medium">{rep.replicaId}</span>
                          <span
                            className="inline-flex items-center gap-1 font-mono-telemetry text-[11px]"
                            style={{
                              color: !healthy
                                ? "var(--studio-crimson)"
                                : lagging
                                  ? "var(--studio-amber)"
                                  : "var(--studio-emerald)"
                            }}
                          >
                            {healthy ? (
                              <CheckCircle2 className="h-3 w-3" />
                            ) : (
                              <AlertTriangle className="h-3 w-3" />
                            )}
                            {rep.status} · v{rep.loadedGeneration}
                          </span>
                        </div>
                        {rep.lastError && (
                          <p className="mt-1 truncate text-[11px]" style={{ color: "var(--studio-crimson)" }}>
                            {rep.lastError}
                          </p>
                        )}
                      </div>
                    );
                  })
                )}
              </div>

              <button
                type="button"
                disabled={!allowed || busyShard === sid}
                onClick={() => handleReconcile(sid)}
                className="inline-flex w-full items-center justify-center gap-1.5 rounded-xl border py-2 text-xs font-medium disabled:opacity-40"
                style={{
                  borderColor: "var(--studio-border-strong)",
                  color: "var(--studio-ink-secondary)"
                }}
              >
                <RefreshCw className={`h-3.5 w-3.5 ${busyShard === sid ? "animate-spin" : ""}`} />
                Trigger Catch-up Reconciliation
              </button>
            </div>
          );
        })}
      </div>
    </div>
  );
}

export function IndexSegmentsModule({
  cluster,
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

  const barItems = segmentRows.slice(0, 12).map((row) => ({
    label: `S${row.shardId} · ${row.segmentId}`,
    value: row.docCount,
    color: "var(--studio-violet)"
  }));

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
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
          message={errorMessage}
          onRetry={onRefresh}
        />
      )}

      <div
        className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border p-4"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div>
          <h2 className="text-sm font-semibold">Flush Active Indexer Segment Buffers</h2>
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Force immutable WAL + postings segment publication on Indexing Worker before scheduled batch threshold.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {[0, 1, 2].map((sid) => (
            <button
              key={sid}
              type="button"
              disabled={!allowed || flushingShard === sid}
              onClick={() => handleFlush(sid)}
              className="inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium disabled:opacity-40"
              style={{ borderColor: "var(--studio-border-strong)" }}
            >
              <HardDrive className="h-3.5 w-3.5" style={{ color: "var(--studio-accent)" }} />
              {flushingShard === sid ? `Flushing S${sid}…` : `Flush Shard ${sid}`}
            </button>
          ))}
        </div>
      </div>

      {flushNotice && (
        <div
          className="rounded-xl border px-4 py-2.5 text-xs"
          style={{
            backgroundColor: "var(--studio-surface)",
            borderColor: "var(--studio-border-strong)",
            color: "var(--studio-emerald)"
          }}
        >
          {flushNotice}
        </div>
      )}

      <HorizontalBarChart
        title="Documents per Published Segment"
        subtitle="Active immutable segments across latest shard manifests"
        items={barItems}
        emptyMessage="No immutable segments published to latest manifests yet."
      />

      <div
        className="overflow-hidden rounded-2xl border"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="border-b px-5 py-3.5" style={{ borderColor: "var(--studio-border)" }}>
          <h2 className="text-sm font-semibold">Active Segment Manifest Inventory</h2>
        </div>

        {segmentRows.length === 0 ? (
          <div className="p-8 text-center text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            No published segments found across current shard manifests.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead style={{ backgroundColor: "var(--studio-elevated)", color: "var(--studio-ink-muted)" }}>
                <tr>
                  <th className="px-4 py-2.5 font-medium">Shard</th>
                  <th className="px-4 py-2.5 font-medium">Gen</th>
                  <th className="px-4 py-2.5 font-medium">Segment ID</th>
                  <th className="px-4 py-2.5 font-medium">Live Docs</th>
                  <th className="px-4 py-2.5 font-medium">MinIO Prefix</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/80 tabular-nums-metric">
                {segmentRows.map((row) => (
                  <tr key={`${row.shardId}-${row.segmentId}`}>
                    <td className="px-4 py-3 font-mono-telemetry">S{row.shardId}</td>
                    <td className="px-4 py-3 font-mono-telemetry">v{row.generation}</td>
                    <td className="px-4 py-3 font-mono-telemetry font-medium">{row.segmentId}</td>
                    <td className="px-4 py-3 font-mono-telemetry">{row.docCount.toLocaleString()}</td>
                    <td className="px-4 py-3 font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-muted)" }}>
                      {row.minioPrefix}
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
  const totalSegments = (cluster?.latestManifests ?? []).reduce(
    (sum, m) => sum + m.segments.length,
    0
  );

  return (
    <div className="space-y-5">
      {errorMessage && (
        <SubsystemOfflineBanner
          title="Index Manager Unreachable"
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
            Total Live Indexed Docs
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {totalLiveDocs.toLocaleString()}
          </p>
        </div>
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Active Immutable Segments
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {totalSegments}
          </p>
        </div>
        <div
          className="rounded-2xl border p-4"
          style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
        >
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Pipeline Services Healthy
          </p>
          <p className="mt-2 font-mono-telemetry text-2xl font-semibold tabular-nums-metric">
            {pipelineServices.filter((s) => s.status === "UP").length}/{pipelineServices.length}
          </p>
        </div>
      </div>

      <AreaTelemetryChart
        title="Live Indexed Corpus & Fetched Pages Trend (SSE)"
        subtitle="Cumulative documents across shard manifests vs crawler fetched corpus"
        labels={labels}
        series={[
          { key: "indexed", label: "Indexed Docs", color: "#10b981", values: docsSeries },
          { key: "fetched", label: "Crawled Fetched", color: "#38bdf8", values: fetchedSeries }
        ]}
      />

      <div className="grid gap-4 md:grid-cols-3">
        {pipelineServices.map((svc) => (
          <div
            key={svc.id}
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
          >
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-semibold">{svc.name}</h3>
              <span
                className="font-mono-telemetry text-xs font-semibold"
                style={{ color: svc.status === "UP" ? "var(--studio-emerald)" : "var(--studio-crimson)" }}
              >
                {svc.status}
              </span>
            </div>
            <p className="mt-2 text-xs tabular-nums-metric" style={{ color: "var(--studio-ink-muted)" }}>
              JVM Used: {svc.jvmMemoryUsedMb !== null ? `${svc.jvmMemoryUsedMb} MB` : "—"} ·{" "}
              {svc.responseTimeMs ?? "—"} ms
            </p>
          </div>
        ))}
      </div>
    </div>
  );
}
