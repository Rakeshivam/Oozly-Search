"use client";

import React, { useCallback, useEffect, useState } from "react";
import { useRouter } from "next/navigation";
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
import {
  FigmaIcon,
  type FigmaAssetName,
  StatusPill,
  StudioLogoMark
} from "./StudioPrimitives";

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
  items: Array<{ id: ModuleId; label: string; icon: FigmaAssetName }>;
}

const NAV_GROUPS: NavGroup[] = [
  {
    group: "Control Plane",
    items: [
      { id: "system-overview", label: "System Overview", icon: "imgSystemOverviewOutlineIcon" },
      { id: "service-health", label: "Service Health", icon: "imgServiceHealthOutlineIcon" }
    ]
  },
  {
    group: "Crawler",
    items: [
      { id: "crawl-jobs", label: "Crawl Jobs", icon: "imgCrawlJobsOutlineIcon" },
      { id: "crawler-workers", label: "Crawler Workers", icon: "imgCrawlerWorkersOutlineIcon" },
      { id: "crawl-frontier", label: "Crawl Frontier", icon: "imgCrawlFrontierOutlineIcon" }
    ]
  },
  {
    group: "Index & Shards",
    items: [
      { id: "index-generations", label: "Index Generations", icon: "imgIndexGenerationsOutlineIcon" },
      { id: "index-shards", label: "Index Shards", icon: "imgIndexShardsOutlineIcon" },
      { id: "index-segments", label: "Index Segments", icon: "imgIndexSegmentsOutlineIcon" },
      { id: "indexing-throughput", label: "Indexing Throughput", icon: "imgIndexingThroughputOutlineIcon" }
    ]
  },
  {
    group: "Search & Ranking",
    items: [
      { id: "search-analytics", label: "Search Analytics", icon: "imgSearchAnalyticsOutlineIcon" },
      { id: "query-latency", label: "Query Latency", icon: "imgQueryLatencyOutlineIcon" },
      { id: "zero-result-searches", label: "Zero-Result Searches", icon: "imgZeroResultSearchesOutlineIcon" },
      { id: "ranking-diagnostics", label: "Ranking Diagnostics", icon: "imgRankingDiagnosticsOutlineIcon" }
    ]
  }
];

const MODULE_DESCRIPTIONS: Record<ModuleId, string> = {
  "system-overview": "Live status of the Oozly Search control plane.",
  "service-health": "Probe health, JVM utilization, and operational events.",
  "crawl-jobs": "Queue trusted seed domains and manage crawl budgets.",
  "crawler-workers": "Lease ownership, expiry, and active fetcher capacity.",
  "crawl-frontier": "Inspect URL states across the crawl pipeline.",
  "index-generations": "Published immutable generations and shard manifests.",
  "index-shards": "Replica health, catch-up state, and reconciliation.",
  "index-segments": "Segment density and flush operations by shard.",
  "indexing-throughput": "Live indexing and fetch volume over time.",
  "search-analytics": "Query volume, profile distribution, and recent searches.",
  "query-latency": "Latency percentiles for production search traffic.",
  "zero-result-searches": "Queries with no matching documents, grouped by opportunity.",
  "ranking-diagnostics": "Compare ranking profiles and inspect signal contributions."
};

const SEARCH_WEB_URL = process.env.NEXT_PUBLIC_SEARCH_WEB_URL ?? "http://localhost:3000";

const VALID_MODULE_IDS = new Set<ModuleId>([
  "system-overview",
  "service-health",
  "crawl-jobs",
  "crawler-workers",
  "crawl-frontier",
  "index-generations",
  "index-shards",
  "index-segments",
  "indexing-throughput",
  "search-analytics",
  "query-latency",
  "zero-result-searches",
  "ranking-diagnostics"
]);

function snapshotToHistoryPoint(snap: StudioTelemetrySnapshot): TelemetryHistoryPoint {
  const totalIndexedDocs = (snap.cluster?.latestManifests ?? []).reduce(
    (sum, m) => sum + m.totalLiveDocs,
    0
  );
  const fetchedPages = snap.crawler?.statusCounts?.FETCHED ?? 0;
  const probeTimes = snap.services
    .map((service) => service.responseTimeMs)
    .filter((value): value is number => value !== null)
    .sort((a, b) => a - b);
  const probePercentile = (fraction: number) =>
    probeTimes.length > 0
      ? probeTimes[Math.floor((probeTimes.length - 1) * fraction)]
      : null;
  const committedGenerations = snap.cluster?.committedGenerationsByShard ?? {};
  const generationValues = [
    ...Object.values(committedGenerations),
    ...(snap.cluster?.latestManifests ?? []).map((manifest) => manifest.generation)
  ];
  const manifestGeneration = generationValues.length > 0 ? Math.max(...generationValues) : null;
  const lagForShard = (shardId: number) => {
    const replicas = (snap.cluster?.replicas ?? []).filter((replica) => replica.shardId === shardId);
    if (replicas.length === 0) return null;
    const committed = Number(committedGenerations[String(shardId)] ?? 0);
    const oldestReplicaGeneration = Math.min(...replicas.map((replica) => replica.loadedGeneration));
    return Math.max(0, committed - oldestReplicaGeneration);
  };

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
    fetchedPages,
    probeP50Ms: probePercentile(0.5),
    probeP95Ms: probePercentile(0.95),
    manifestGeneration,
    shard0Lag: lagForShard(0),
    shard1Lag: lagForShard(1),
    shard2Lag: lagForShard(2),
    zeroResultQueries: snap.analytics?.zeroResultQueries ?? null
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

  const selectModule = useCallback((nextId: ModuleId, queryOverride?: string) => {
    setActiveModule(nextId);
    if (queryOverride !== undefined) {
      setDiagQuerySeed(queryOverride);
    }
    if (typeof window !== "undefined") {
      const params = new URLSearchParams(window.location.search);
      params.set("tab", nextId);
      if (queryOverride !== undefined) {
        params.set("q", queryOverride);
      } else if (nextId !== "ranking-diagnostics") {
        params.delete("q");
      }
      const nextUrl = `${window.location.pathname}?${params.toString()}`;
      window.history.pushState(null, "", nextUrl);
    }
  }, []);

  useEffect(() => {
    const syncFromLocation = () => {
      const params = new URLSearchParams(window.location.search);
      const tab = params.get("tab") as ModuleId | null;
      const q = params.get("q");
      if (tab && VALID_MODULE_IDS.has(tab)) {
        setActiveModule(tab);
      } else if (!tab) {
        setActiveModule("system-overview");
      }
      if (q && q.trim()) {
        setDiagQuerySeed(q.trim());
      }
    };
    syncFromLocation();
    window.addEventListener("popstate", syncFromLocation);
    return () => window.removeEventListener("popstate", syncFromLocation);
  }, []);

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
  const upServiceCount = snapshot.services.filter((service) => service.status === "UP").length;
  const totalServiceCount = snapshot.services.length;
  const systemDegraded = snapshot.errors.length > 0 || upServiceCount < totalServiceCount;

  const renderNavGroups = (compactMobile: boolean) => (
    <nav aria-label="Studio dashboard modules" className={compactMobile ? "space-y-3" : "space-y-4"}>
      {NAV_GROUPS.map((group) => (
        <div key={group.group} className="flex flex-col gap-[4px]">
          <p
            className="text-[10px] font-semibold leading-normal"
            style={{ color: "var(--studio-ink-muted)" }}
          >
            {group.group}
          </p>
          <div className="flex flex-col gap-[2px]">
            {group.items.map((item) => {
              const active = activeModule === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => {
                    selectModule(item.id);
                    setMobileMenuOpen(false);
                  }}
                  className={`flex w-fit items-center whitespace-nowrap transition-colors ${
                    compactMobile
                      ? "gap-[8px] rounded-[6px] p-[7px] text-[10px]"
                      : "gap-[9px] rounded-[7px] p-[8px] text-[11px]"
                  } ${active ? "font-semibold" : "font-medium hover:bg-[#f8fafc]"}`}
                  style={{
                    backgroundColor: active ? "#eff6ff" : "transparent",
                    color: active ? "var(--studio-accent)" : "var(--studio-ink-secondary)"
                  }}
                >
                  <FigmaIcon name={item.icon} size={20} />
                  <span>{item.label}</span>
                </button>
              );
            })}
          </div>
        </div>
      ))}
    </nav>
  );

  const DesktopSidebarContent = (
    <div className="flex h-full flex-col justify-between p-[16px]">
      <div className="flex flex-col gap-[17px]">
        <div className="flex items-center gap-[9px]">
          <StudioLogoMark size={24} />
          <span className="text-[15px] font-semibold tracking-tight text-[#0f172a]">
            Oozly Studio
          </span>
        </div>
        {renderNavGroups(false)}
      </div>

      <div
        className="flex items-center gap-[8px] border-t pt-[10px] pb-[34px] lg:pb-[10px]"
        style={{ borderColor: "var(--studio-border)" }}
      >
        <FigmaIcon name="imgRoleAvatarDesktop" size={30} />
        <div className="min-w-0 flex-1">
          <p className="truncate text-[10px] font-medium text-[var(--studio-ink)]">
            {user.displayName} · {user.role}
          </p>
        </div>
      </div>
    </div>
  );

  return (
    <div className="flex min-h-screen bg-[#f8fafc]">
      {/* Desktop rail */}
      <aside
        className="hidden w-[244px] shrink-0 border-r bg-white lg:block"
        style={{ borderColor: "var(--studio-border)" }}
      >
        <div className="sticky top-0 h-screen overflow-y-auto">{DesktopSidebarContent}</div>
      </aside>

      {/* Mobile drawer (positioned cleanly below 58px mobile topbar matching Figma) */}
      {mobileMenuOpen && (
        <div className="fixed inset-x-0 top-[58px] bottom-0 z-50 flex bg-slate-900/20 lg:hidden">
          <aside
            className="flex h-full w-[286px] flex-col justify-between overflow-y-auto border-r bg-white p-[14px] shadow-xl"
            style={{ backgroundColor: "var(--studio-surface)", borderColor: "var(--studio-border)" }}
            aria-label="Mobile navigation"
          >
            <div>{renderNavGroups(true)}</div>
            <div className="mt-4 flex flex-col gap-[8px] border-t pt-[10px]" style={{ borderColor: "var(--studio-border)" }}>
              <div className="flex items-center gap-[7px]">
                <FigmaIcon name="imgRoleAvatar" size={28} />
                <span className="min-w-0 flex-1 truncate text-[10px] font-medium text-[#0f172a]">
                  {user.displayName}
                </span>
                <StatusPill className="rounded-[10px] p-[6px] text-[9px] leading-none" tone="blue">
                  {user.role}
                </StatusPill>
              </div>
              <button
                type="button"
                onClick={() => void handleLogout()}
                className="flex h-[40px] w-full items-center gap-[8px] rounded-[6px] border border-[#e2e8f0] bg-white p-[8px] text-[10px] font-medium text-[#0f172a] hover:bg-[#f8fafc]"
              >
                <FigmaIcon name="imgSignOutIcon" size={16} />
                <span>Sign Out</span>
              </button>
            </div>
          </aside>
          <button
            type="button"
            className="flex-1 cursor-default"
            onClick={() => setMobileMenuOpen(false)}
            aria-label="Close navigation menu"
          />
        </div>
      )}

      {/* Main Content Area */}
      <div className="flex min-w-0 flex-1 flex-col">
        <header
          className="sticky top-0 z-30 grid h-[58px] shrink-0 grid-cols-[1fr_auto_1fr] items-center border-b bg-white px-[12px] lg:flex lg:h-[64px] lg:justify-between lg:px-[22px]"
          style={{
            borderColor: "var(--studio-border)"
          }}
        >
          <div className="flex min-w-0 items-center gap-3 justify-self-start">
            <button
              type="button"
              className="rounded-md p-1 text-[var(--studio-ink-secondary)] hover:bg-[var(--studio-hover)] lg:hidden"
              onClick={() => setMobileMenuOpen((open) => !open)}
              aria-label={mobileMenuOpen ? "Close navigation menu" : "Open navigation menu"}
            >
              <FigmaIcon name="imgHamburgerMenu" size={20} />
            </button>
            <a
              href={SEARCH_WEB_URL}
              target="_blank"
              rel="noreferrer"
              className="hidden items-center gap-[6px] text-[11px] font-medium text-[#475569] hover:text-[#0f172a] lg:inline-flex"
            >
              <FigmaIcon name="imgGroup" size={20} />
              <span>Oozly Search</span>
            </a>
          </div>

          <div className="flex items-center gap-[8px] whitespace-nowrap justify-self-center lg:hidden">
            <StudioLogoMark size={22} />
            <span className="text-[14px] font-semibold text-[#0f172a]">Oozly Studio</span>
          </div>

          <div className="flex items-center gap-2.5 justify-self-end lg:gap-3">
            <span
              className="hidden items-center gap-[5px] text-[10px] font-semibold lg:inline-flex"
              style={{ color: sseState === "reconnecting" ? "var(--studio-amber)" : "var(--studio-emerald)" }}
            >
              <span
                className="h-[7px] w-[7px] rounded-full"
                style={{
                  backgroundColor:
                    sseState === "live"
                      ? "var(--studio-emerald)"
                      : sseState === "reconnecting"
                        ? "var(--studio-amber)"
                        : "var(--studio-ink-muted)"
                }}
              />
              {sseState === "live" ? "SSE Live" : sseState === "reconnecting" ? "Reconnecting" : "Connecting"}
            </span>
            <span className="hidden font-mono-telemetry text-[10px] text-[#475569] lg:inline">
              {new Date(snapshot.timestamp).toLocaleTimeString([], {
                hour: "2-digit",
                minute: "2-digit",
                second: "2-digit",
                hour12: false
              })}{" "}
              UTC
            </span>
            <button
              type="button"
              onClick={handleManualRefresh}
              disabled={refreshing}
              className="hidden h-[40px] items-center gap-[4px] rounded-[6px] border border-[#e2e8f0] bg-white px-[7px] py-[8px] text-[11px] font-medium text-[#0f172a] transition-colors hover:bg-[#f8fafc] disabled:opacity-50 lg:inline-flex"
            >
              <FigmaIcon
                name="imgRefreshButtonActionIcon"
                size={13}
                className={refreshing ? "animate-spin" : ""}
              />
              Refresh
            </button>
            <a
              href={SEARCH_WEB_URL}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-[4px] whitespace-nowrap rounded-md px-1.5 py-1 text-[10px] font-medium text-[#475569] hover:bg-[var(--studio-hover)] lg:hidden"
              aria-label="Open Oozly Search"
            >
              <FigmaIcon name="imgOozlySearchAppSwitcher" size={15} />
              <span>Search</span>
            </a>
            <button
              type="button"
              onClick={handleLogout}
              className="hidden items-center gap-[5px] rounded-md px-1.5 py-1.5 text-[10px] font-medium text-[#475569] hover:bg-[var(--studio-hover)] lg:inline-flex"
            >
              <FigmaIcon name="imgSignOutIcon" size={16} />
              Sign Out
            </button>
            <div className="hidden items-center gap-2 lg:flex">
              <FigmaIcon name="imgRoleAvatarDesktop" size={30} />
              <StatusPill
                className="rounded-[9px] p-[5px] text-[9px] leading-none"
                tone="blue"
              >
                {user.role}
              </StatusPill>
            </div>
          </div>
        </header>

        <main className="mx-auto w-full max-w-[1440px] flex-1 p-[14px] lg:p-[24px]">
          <div className="mb-[14px] flex flex-col gap-[8px]">
            <div className="flex items-start justify-between gap-3">
              <h1 className="text-[20px] font-semibold leading-normal tracking-tight text-[var(--studio-ink)] lg:text-[23px]">
                {activeNavMeta.label}
              </h1>
              <StatusPill
                className="shrink-0 rounded-[10px] p-[5px] text-[9px] leading-none"
                tone={systemDegraded ? "amber" : "green"}
              >
                {systemDegraded
                  ? `${Math.max(0, upServiceCount)}/${totalServiceCount} UP · Degraded`
                  : `${upServiceCount}/${totalServiceCount} UP · Healthy`}
              </StatusPill>
            </div>
            <p className="text-[12px] leading-normal text-[var(--studio-ink-secondary)]">
              {MODULE_DESCRIPTIONS[activeModule]}
            </p>
          </div>
          {activeModule === "system-overview" && (
            <SystemOverviewModule
              snapshot={snapshot}
              history={history}
              onSelectModule={(id) => {
                if (VALID_MODULE_IDS.has(id as ModuleId)) {
                  selectModule(id as ModuleId);
                }
              }}
            />
          )}
          {activeModule === "service-health" && (
            <ServiceHealthModule snapshot={snapshot} history={history} onRefresh={handleManualRefresh} />
          )}
          {activeModule === "crawl-jobs" && (
            <CrawlJobsModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={crawlerErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "crawler-workers" && (
            <CrawlerWorkersModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              history={history}
              role={user.role}
              errorMessage={crawlerErr}
              onRefresh={handleManualRefresh}
            />
          )}
          {activeModule === "crawl-frontier" && (
            <CrawlFrontierModule
              crawler={snapshot.crawler}
              services={snapshot.services}
              history={history}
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
              onOpenRankingDiag={(q) => selectModule("ranking-diagnostics", q)}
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
              onOpenRankingDiag={(q) => selectModule("ranking-diagnostics", q)}
            />
          )}
          {activeModule === "ranking-diagnostics" && (
            <RankingDiagnosticsModule
              key={diagQuerySeed}
              initialQuery={diagQuerySeed}
              analytics={snapshot.analytics}
            />
          )}
        </main>
      </div>
    </div>
  );
}
