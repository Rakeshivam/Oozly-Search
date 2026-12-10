/**
 * Server-side internal service locations for Oozly Studio BFF routes.
 * Never expose these URLs or internal tokens in NEXT_PUBLIC_* env variables.
 */
export interface MonitoredServiceDef {
  id: string;
  name: string;
  role: string;
  port: number;
  baseUrl: string;
}

function cleanUrl(value: string | undefined, fallback: string): string {
  const trimmed = value?.trim();
  return (trimmed && trimmed.length > 0 ? trimmed : fallback).replace(/\/+$/, "");
}

export function getStudioServiceUrls() {
  const crawlerCoordinator = cleanUrl(
    process.env.OOZLY_CRAWLER_COORDINATOR_URL,
    "http://localhost:8081"
  );
  const fetcherWorker = cleanUrl(process.env.OOZLY_FETCHER_WORKER_URL, "http://localhost:8082");
  const documentProcessor = cleanUrl(
    process.env.OOZLY_DOCUMENT_PROCESSOR_URL,
    "http://localhost:8083"
  );
  const indexingWorker = cleanUrl(process.env.OOZLY_INDEXING_WORKER_URL, "http://localhost:8084");
  const indexManager = cleanUrl(process.env.OOZLY_INDEX_MANAGER_URL, "http://localhost:8085");
  const queryCoordinator = cleanUrl(
    process.env.OOZLY_QUERY_COORDINATOR_URL,
    "http://localhost:8086"
  );
  const rankingService = cleanUrl(process.env.OOZLY_RANKING_SERVICE_URL, "http://localhost:8087");

  const shardNodesRaw = cleanUrl(
    process.env.OOZLY_SHARD_NODE_URLS,
    "http://localhost:8090,http://localhost:8091"
  );
  const shardNodes = shardNodesRaw
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean)
    .map((u) => u.replace(/\/+$/, ""));

  return {
    crawlerCoordinator,
    fetcherWorker,
    documentProcessor,
    indexingWorker,
    indexManager,
    queryCoordinator,
    rankingService,
    shardNodes
  };
}

export function getMonitoredServices(): MonitoredServiceDef[] {
  const urls = getStudioServiceUrls();
  const list: MonitoredServiceDef[] = [
    {
      id: "crawler-coordinator",
      name: "Crawler Coordinator",
      role: "Frontier & Leases",
      port: 8081,
      baseUrl: urls.crawlerCoordinator
    },
    {
      id: "fetcher-worker",
      name: "Fetcher Worker",
      role: "HTTP & Robots Fetch",
      port: 8082,
      baseUrl: urls.fetcherWorker
    },
    {
      id: "document-processor",
      name: "Document Processor",
      role: "Jsoup & SimHash",
      port: 8083,
      baseUrl: urls.documentProcessor
    },
    {
      id: "indexing-worker",
      name: "Indexing Worker",
      role: "Immutable Segments",
      port: 8084,
      baseUrl: urls.indexingWorker
    },
    {
      id: "index-manager",
      name: "Index Manager",
      role: "Manifests & Replicas",
      port: 8085,
      baseUrl: urls.indexManager
    },
    {
      id: "query-coordinator",
      name: "Query Coordinator",
      role: "Scatter-Gather Search",
      port: 8086,
      baseUrl: urls.queryCoordinator
    },
    {
      id: "ranking-service",
      name: "Ranking Service",
      role: "Global Top-K Merge",
      port: 8087,
      baseUrl: urls.rankingService
    }
  ];

  urls.shardNodes.forEach((url, idx) => {
    let port = 8090 + idx;
    try {
      const parsed = new URL(url);
      if (parsed.port) {
        port = Number.parseInt(parsed.port, 10);
      }
    } catch {
      // keep default inferred port
    }
    list.push({
      id: `search-shard-node-${idx}`,
      name: `Search Shard Node #${idx + 1}`,
      role: "Segment Reader & BM25F",
      port,
      baseUrl: url
    });
  });

  return list;
}

export function buildInternalAuthHeaders(): HeadersInit {
  const headers: Record<string, string> = { Accept: "application/json" };
  const token = process.env.OOZLY_INTERNAL_API_TOKEN?.trim();
  if (token) {
    headers["X-Internal-Token"] = token;
  }
  return headers;
}
