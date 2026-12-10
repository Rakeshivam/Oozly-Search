"use client";

import React, { useCallback, useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import {
  Activity,
  BarChart3,
  Cpu,
  Database,
  Gauge,
  GitCommit,
  Globe,
  HardDrive,
  HeartPulse,
  LayoutDashboard,
  ListTree,
  LogOut,
  Menu,
  Radio,
  RefreshCw,
  SearchX,
  ShieldCheck,
  Sparkles,
  Users,
  X
} from "lucide-react";
import { fetchStudioOverview, logoutStudio } from "@/lib/studio-client";
import type {
  StudioSessionUser,
  StudioTelemetrySnapshot,
  TelemetryHistoryPoint
} from "@/lib/types";
import {
  CrawlFrontierModule,
  CrawlerWorkersModule,
  CrawlJobsModule
} from "./modules/CrawlerModules";
import {
  IndexGenerationsModule,
  IndexingThroughputModule,
  IndexSegmentsModule,
  IndexShardsModule
} from "./modules/IndexClusterModules";
import {
  QueryLatencyModule,
  RankingDiagnosticsModule,
  SearchAnalyticsModule,
  ZeroResultSearchesModule
} from "./modules/SearchAnalyticsModules";
import { ServiceHealthModule, SystemOverviewModule } from "./modules/SystemOverviewAndHealth";

type ModuleId =
  | "system-overview"
  | "crawl-jobs"
  | "crawler-workers"
  | "crawl-frontier"
  | "index-generations"
  | "index-shards"
  | "index-segments"
  | "indexing-throughput"
  | "search-analytics"
  | "query-latency"
  | "zero-result-searches"
  | "ranking-diagnostics"
  | "service-health";

interface NavGroup {
  group: string;
  items: Array<{ id: ModuleId; label: string; icon: React.ComponentType<{ className?: string }> }>;
}

const NAV_GROUPS: NavGroup[] = [
  {
    group: "Control Plane",
    items: [
      { id: "system-overview", label: "System overview", icon: LayoutDashboard },
      { id: "service-health", label: "Service health", icon: HeartPulse }
    ]
  },
  {
    group: "Distributed Crawler",
    items: [
      { id: "crawl-jobs", label: "Crawl jobs", icon: Globe },
      { id: "crawler-workers", label: "Crawler workers", icon: Users },
      { id: "crawl-frontier", label: "Crawl frontier", icon: ListTree }
    ]
  },
  {
    group: "Index & Shards",
    items: [
      { id: "index-generations", label: "Index generations", icon: GitCommit },
      { id: "index-shards", label: "Index shards", icon: Database },
      { id: "index-segments", label: "Index segments", icon: HardDrive },
      { id: "indexing-throughput", label: "Indexing throughput", icon: Gauge }
    ]
  },
  {
    group: "Search & Ranking",
    items: [
      { id: "search-analytics", label: "Search analytics", icon: BarChart3 },
      { id: "query-latency", label: "Query latency", icon: Activity },
      { id: "zero-result-searches", label: "Zero-result searches", icon: SearchX },
      { id: "ranking-diagnostics", label: "Ranking diagnostics", icon: Sparkles }
    ]
  }
];

function snapshotToHistoryPoint(snap: StudioTelemetrySnapshot): TelemetryHistoryPoint {
  const totalIndexedDocs = (snap.cluster?.latestManifests ?? []).reduce(
    (sum, m) => sum + m.totalLiveDocs,
    0
  );
  const fetchedPages = snap.crawler?.statusCounts?.FETCHED ?? 0;
  return {
    timestamp: snap.timestamp,
    label: new Date(snap.timestamp).toLocaleTimeString([], {
      hour12: false,
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit"
    }),
    totalIndexedDocs,
    totalQueries: snap.analytics?.totalQueries ?? 0,
    p50Ms: snap.analytics?.latency.p50Ms ?? 0,
    p95Ms: snap.analytics?.latency.p95Ms ?? 0,
    p99Ms: snap.analytics?.latency.p99Ms ?? 0,
    fetchedPages
  };
}

export function StudioWorkspace({
  user,
  initialSnapshot
}: {
  user: StudioSessionUser;
  initialSnapshot: StudioTelemetrySnapshot;
}) {
  const router = useRouter();
  const [activeModule, setActiveModule] = useState<ModuleId>("system-overview");
  const [diagQuerySeed, setDiagQuerySeed] = useState("distributed search");
  const [snapshot, setSnapshot] = useState<StudioTelemetrySnapshot>(initialSnapshot);
  const [history, setHistory] = useState<TelemetryHistoryPoint[]>(() => [
    snapshotToHistoryPoint(initialSnapshot)
  ]);
  const [sseState, setSseState] = useState<"connecting" | "live" | "reconnecting">("connecting");
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [refreshing, setRefreshing] = useState(false);

  const pushSnapshot = useCallback((next: StudioTelemetrySnapshot) => {
    setSnapshot(next);
    setHistory((prev) => [...prev.slice(-29), snapshotToHistoryPoint(next)]);
  }, []);

  // Subscribe to Server-Sent Events live telemetry stream
  useEffect(() => {
    let closed = false;
    setSseState("connecting");
    const source = new EventSource("/api/studio/stream");

    source.addEventListener("open", () => {
      if (!closed) {
        setSseState("live");
      }
    });

    source.addEventListener("telemetry", (event: MessageEvent<string>) => {
      if (closed) return;
      try {
        const parsed = JSON.parse(event.data) as StudioTelemetrySnapshot;
        pushSnapshot(parsed);
        setSseState("live");
      } catch {
        // Ignore malformed telemetry frame
      }
    });

    source.addEventListener("error", () => {
      if (!closed) {
        setSseState("reconnecting");
      }
    });

    return () => {
      closed = true;
      source.close();
    };
  }, [pushSnapshot]);

  const handleManualRefresh = async () => {
    setRefreshing(true);
    try {
      const next = await fetchStudioOverview();
      pushSnapshot(next);
    } catch {
      // Keep existing snapshot errors intact
    } finally {
      setRefreshing(false);
    }
  };

  const handleLogout = async () => {
    await logoutStudio();
    router.push("/login");
    router.refresh();
  };

  const crawlerErr = snapshot.errors.find((e) => e.subsystem === "crawler")?.message;
  const clusterErr = snapshot.errors.find((e) => e.subsystem === "cluster")?.message;
  const analyticsErr = snapshot.errors.find((e) => e.subsystem === "analytics")?.message;

  const activeNavMeta =
    NAV_GROUPS.flatMap((g) => g.items).find((item) => item.id === activeModule) ??
    NAV_GROUPS[0].items[0];

  const SidebarContent = (
    <div className="flex h-full flex-col justify-between p-4">
      <div className="space-y-6">
        <div className="flex items-center justify-between px-2">
          <div className="flex items-center gap-2.5">
            <div
              className="flex h-8 w-8 items-center justify-center rounded-xl border"
              style={{
                backgroundColor: "var(--studio-elevated)",
                borderColor: "var(--studio-border-strong)"
              }}
            >
              <Cpu className="h-4 w-4" style={{ color: "var(--studio-accent)" }} />
            </div>
            <div>
              <p className="text-sm font-semibold tracking-tight">
                Oozly <span style={{ color: "var(--studio-accent)" }}>Studio</span>
              </p>
              <p className="text-[10px]" style={{ color: "var(--studio-ink-muted)" }}>
                Observability Plane
              </p>
            </div>
          </div>
          <button
            type="button"
            className="lg:hidden rounded p-1"
            onClick={() => setMobileMenuOpen(false)}
            aria-label="Close navigation menu"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <nav aria-label="Studio dashboard modules" className="space-y-5">
          {NAV_GROUPS.map((group) => (
            <div key={group.group}>
              <p
                className="mb-1.5 px-2.5 text-[10px] font-semibold uppercase tracking-wider"
                style={{ color: "var(--studio-ink-muted)" }}
              >
                {group.group}
              </p>
              <div className="space-y-0.5">
                {group.items.map((item) => {
                  const Icon = item.icon;
                  const active = activeModule === item.id;
                  return (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => {
                        setActiveModule(item.id);
                        setMobileMenuOpen(false);
                      }}
                      className="flex w-full items-center gap-2.5 rounded-xl px-2.5 py-2 text-xs font-medium transition-colors"
                      style={{
                        backgroundColor: active ? "var(--studio-elevated)" : "transparent",
                        color: active ? "var(--studio-accent)" : "var(--studio-ink-secondary)"
                      }}
                    >
                      <Icon className="h-4 w-4 shrink-0" />
                      <span>{item.label}</span>
                    </button>
                  );
                })}
              </div>
            </div>
          ))}
        </nav>
      </div>

      <div
        className="rounded-xl border p-3 text-xs space-y-2.5"
        style={{ backgroundColor: "var(--studio-elevated)", borderColor: "var(--studio-border)" }}
      >
        <div className="flex items-center justify-between">
          <span className="font-medium truncate">{user.displayName}</span>
          <span
            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 font-mono-telemetry text-[10px] font-semibold"
            style={{
              backgroundColor: "rgba(56, 189, 248, 0.14)",
              color: "var(--studio-accent)"
            }}
          >
            <ShieldCheck className="h-3 w-3" />
            {user.role}
          </span>
        </div>
        <button
          type="button"
          onClick={handleLogout}
          className="inline-flex w-full items-center justify-center gap-1.5 rounded-lg border py-1.5 text-xs transition-colors hover:bg-slate-800/70"
          style={{ borderColor: "var(--studio-border-strong)", color: "var(--studio-ink-secondary)" }}
        >
          <LogOut className="h-3.5 w-3.5" />
          Sign out ({user.username})
        </button>
      </div>
    </div>
  );

  return (
    <div className="min-h-screen flex">
      {/* Desktop rail */}
      <aside
        className="hidden lg:block w-64 shrink-0 border-r"
        style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
      >
        <div className="sticky top-0 h-screen overflow-y-auto">{SidebarContent}</div>
      </aside>

      {/* Mobile drawer */}
      {mobileMenuOpen && (
        <div className="fixed inset-0 z-50 flex lg:hidden bg-black/60">
          <aside
            className="w-72 border-r h-full overflow-y-auto"
            style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
          >
            {SidebarContent}
          </aside>
          <div className="flex-1" onClick={() => setMobileMenuOpen(false)} />
        </div>
      )}

      {/* Main Content Area */}
      <div className="flex-1 min-w-0 flex flex-col">
        <header
          className="sticky top-0 z-30 border-b px-4 py-3 sm:px-6 flex flex-wrap items-center justify-between gap-3 backdrop-blur-md"
          style={{
            backgroundColor: "rgba(8, 12, 20, 0.88)",
            borderColor: "var(--studio-border)"
          }}
        >
          <div className="flex items-center gap-3">
            <button
              type="button"
              className="lg:hidden rounded-lg border p-1.5"
              style={{ borderColor: "var(--studio-border-strong)" }}
              onClick={() => setMobileMenuOpen(true)}
              aria-label="Open navigation menu"
            >
              <Menu className="h-4 w-4" />
            </button>
            <div>
              <h1 className="text-base font-semibold">{activeNavMeta.label}</h1>
              <p className="text-[11px] font-mono-telemetry" style={{ color: "var(--studio-ink-muted)" }}>
                Last updated {new Date(snapshot.timestamp).toLocaleTimeString()}
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2.5">
            <span
              className="inline-flex items-center gap-1.5 rounded-xl border px-2.5 py-1 font-mono-telemetry text-[11px]"
              style={{
                borderColor: "var(--studio-border-strong)",
                color:
                  sseState === "live"
                    ? "var(--studio-emerald)"
                    : sseState === "reconnecting"
                      ? "var(--studio-amber)"
                      : "var(--studio-ink-muted)"
              }}
            >
              <Radio className="h-3 w-3" />
              SSE: {sseState.toUpperCase()}
            </span>
            <button
              type="button"
              onClick={handleManualRefresh}
              disabled={refreshing}
              className="inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium disabled:opacity-50"
              style={{
                backgroundColor: "var(--studio-surface)",
                borderColor: "var(--studio-border-strong)"
              }}
            >
              <RefreshCw className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`} />
              Refresh
            </button>
          </div>
        </header>

        <main className="flex-1 p-4 sm:p-6 max-w-7xl w-full mx-auto">
          {activeModule === "system-overview" && (
            <SystemOverviewModule
              snapshot={snapshot}
              history={history}
              onSelectModule={(id) => setActiveModule(id as ModuleId)}
            />
          )}
          {activeModule === "service-health" && <ServiceHealthModule snapshot={snapshot} />}
          {activeModule === "crawl-jobs" && (
            <CrawlJobsModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              role={user.role}
              errorMessage={crawlerErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "crawler-workers" && (
            <CrawlerWorkersModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              role={user.role}
              errorMessage={crawlerErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "crawl-frontier" && (
            <CrawlFrontierModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              role={user.role}
              errorMessage={crawlerErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "index-generations" && (
            <IndexGenerationsModule
              cluster={snapshot.cluster}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={clusterErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "index-shards" && (
            <IndexShardsModule
              cluster={snapshot.cluster}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={clusterErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "index-segments" && (
            <IndexSegmentsModule
              cluster={snapshot.cluster}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={clusterErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "indexing-throughput" && (
            <IndexingThroughputModule
              cluster={snapshot.cluster}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={clusterErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "search-analytics" && (
            <SearchAnalyticsModule
              analytics={snapshot.analytics}
              history={history}
              errorMessage={analyticsErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "query-latency" && (
            <QueryLatencyModule
              analytics={snapshot.analytics}
              history={history}
              errorMessage={analyticsErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "zero-result-searches" && (
            <ZeroResultSearchesModule
              analytics={snapshot.analytics}
              history={history}
              errorMessage={analyticsErr}
              onRefresh={handleManualRefresh}
              onOpenRankingDiag={(q) => {
                setDiagQuerySeed(q);
                setActiveModule("ranking-diagnostics");
              }}
            />
          )}
          {activeModule === "ranking-diagnostics" && (
            <RankingDiagnosticsModule key={diagQuerySeed} initialQuery={diagQuerySeed} />
          )}
        </main>
      </div>
    </div>
  );
}
