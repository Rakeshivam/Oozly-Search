import {
  buildInternalAuthHeaders,
  getMonitoredServices,
  getStudioServiceUrls,
  type MonitoredServiceDef
} from "./server-config.ts";
import type {
  ClusterOverview,
  CrawlerOverview,
  QueryAnalyticsResponse,
  ServiceHealthItem,
  ServiceStatus,
  StudioTelemetrySnapshot,
  SubsystemError
} from "./types.ts";

async function fetchJsonWithTimeout<T>(url: string, timeoutMs: number): Promise<T> {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method: "GET",
      headers: buildInternalAuthHeaders(),
      signal: ctrl.signal,
      cache: "no-store"
    });
    if (!res.ok) {
      const body = await res.text().catch(() => "");
      throw new Error(`HTTP ${res.status}${body ? `: ${body.slice(0, 120)}` : ""}`);
    }
    return (await res.json()) as T;
  } finally {
    clearTimeout(timer);
  }
}

async function probeServiceHealth(def: MonitoredServiceDef): Promise<ServiceHealthItem> {
  const started = performance.now();
  const checkedAt = new Date().toISOString();

  try {
    const health = await fetchJsonWithTimeout<{ status?: string }>(
      `${def.baseUrl}/actuator/health`,
      1500
    );
    const elapsedMs = Math.round(performance.now() - started);
    const rawStatus = (health.status ?? "UNKNOWN").toUpperCase();
    const status: ServiceStatus =
      rawStatus === "UP" ? "UP" : rawStatus === "OUT_OF_SERVICE" ? "DEGRADED" : "DOWN";

    let jvmMemoryUsedMb: number | null = null;
    try {
      const metric = await fetchJsonWithTimeout<{
        measurements?: Array<{ statistic?: string; value?: number }>;
      }>(`${def.baseUrl}/actuator/metrics/jvm.memory.used`, 800);
      const val = metric.measurements?.[0]?.value;
      if (typeof val === "number" && Number.isFinite(val)) {
        jvmMemoryUsedMb = Math.round(val / (1024 * 1024));
      }
    } catch {
      // Optional metric probe; keep health result accurate without fabrication
    }

    return {
      id: def.id,
      name: def.name,
      role: def.role,
      port: def.port,
      status,
      responseTimeMs: elapsedMs,
      details: `Actuator reported ${rawStatus}`,
      jvmMemoryUsedMb,
      checkedAt
    };
  } catch (err) {
    const elapsedMs = Math.round(performance.now() - started);
    const message = err instanceof Error ? err.message : "Connection refused";
    return {
      id: def.id,
      name: def.name,
      role: def.role,
      port: def.port,
      status: "UNREACHABLE",
      responseTimeMs: elapsedMs,
      details: message.includes("abort") ? "Probe timed out (1500ms)" : message,
      jvmMemoryUsedMb: null,
      checkedAt
    };
  }
}

export async function collectStudioTelemetrySnapshot(): Promise<StudioTelemetrySnapshot> {
  const urls = getStudioServiceUrls();
  const serviceDefs = getMonitoredServices();
  const errors: SubsystemError[] = [];

  const [crawlerResult, clusterResult, analyticsResult, serviceHealthList] =
    await Promise.all([
      fetchJsonWithTimeout<CrawlerOverview>(
        `${urls.crawlerCoordinator}/api/v1/admin/frontier/overview`,
        2200
      ).catch((err) => {
        errors.push({
          subsystem: "crawler",
          message:
            err instanceof Error ? err.message : "Crawler coordinator unavailable"
        });
        return null;
      }),
      fetchJsonWithTimeout<ClusterOverview>(
        `${urls.indexManager}/api/v1/admin/cluster/overview`,
        2200
      ).catch((err) => {
        errors.push({
          subsystem: "cluster",
          message: err instanceof Error ? err.message : "Index manager unavailable"
        });
        return null;
      }),
      fetchJsonWithTimeout<QueryAnalyticsResponse>(
        `${urls.queryCoordinator}/api/v1/admin/analytics`,
        2200
      ).catch((err) => {
        errors.push({
          subsystem: "analytics",
          message: err instanceof Error ? err.message : "Query coordinator unavailable"
        });
        return null;
      }),
      Promise.all(serviceDefs.map(probeServiceHealth))
    ]);

  return {
    timestamp: new Date().toISOString(),
    crawler: crawlerResult,
    cluster: clusterResult,
    analytics: analyticsResult,
    services: serviceHealthList,
    errors
  };
}
