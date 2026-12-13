export type StudioRole = "VIEWER" | "OPERATOR" | "ADMIN";

export interface StudioSessionUser {
  username: string;
  displayName: string;
  role: StudioRole;
  expiresAt: number;
}

export type ServiceStatus = "UP" | "DEGRADED" | "DOWN" | "UNREACHABLE";

export interface ServiceHealthItem {
  id: string;
  name: string;
  role: string;
  port: number;
  status: ServiceStatus;
  responseTimeMs: number | null;
  details: string;
  jvmMemoryUsedMb: number | null;
  checkedAt: string;
}

export interface DomainCrawlSummary {
  domain: string;
  status: string;
  maxConcurrency: number;
  crawlDelayMs: number;
  pagesFetched: number;
  maxPages: number;
  nextAllowedAt: string | null;
}

export interface WorkerLeaseSummary {
  leaseOwner: string;
  activeLeases: number;
  earliestExpiry: string | null;
  latestExpiry: string | null;
}

export interface FrontierUrlSummary {
  urlHash: string;
  canonicalUrl: string;
  domain: string;
  depth: number;
  priority: number;
  status: string;
  leaseOwner: string | null;
  retryCount: number;
  nextFetchAt: string | null;
  lastHttpStatus: number | null;
  lastError: string | null;
  updatedAt: string | null;
}

export interface CrawlerOverview {
  statusCounts: Record<string, number>;
  domains: DomainCrawlSummary[];
  activeWorkers: WorkerLeaseSummary[];
  recentFrontierItems: FrontierUrlSummary[];
  collectedAt: string;
}

export interface ManifestSegmentItem {
  segmentId: string;
  docCount: number;
  minioPrefix: string;
}

export interface ShardManifestDocument {
  shardId: number;
  generation: number;
  totalLiveDocs: number;
  segments: ManifestSegmentItem[];
  publishedAt: string;
}

export interface ReplicaStatusInfo {
  replicaId: string;
  shardId: number;
  baseUrl: string;
  loadedGeneration: number;
  status: string;
  lastHeartbeatAt: string | null;
  lastError: string | null;
}

export interface ReconciliationEntry {
  id: string;
  shardId: number;
  replicaId: string | null;
  action: string;
  details: string | null;
  createdAt: string | null;
}

export interface ClusterOverview {
  committedGenerationsByShard: Record<string, number>;
  latestManifests: ShardManifestDocument[];
  recentGenerations: ShardManifestDocument[];
  replicas: ReplicaStatusInfo[];
  recentReconciliations: ReconciliationEntry[];
  collectedAt: string;
}

export interface QueryLatencyStats {
  p50Ms: number;
  p95Ms: number;
  p99Ms: number;
  avgMs: number;
  maxMs: number;
  sampleCount: number;
}

export interface ZeroResultQueryStat {
  query: string;
  count: number;
  lastSeenAt: string;
  profile: string;
}

export interface RecentQueryStat {
  queryId: string;
  query: string;
  profile: string;
  totalHits: number;
  tookMillis: number;
  partial: boolean;
  executedAt: string;
}

export interface QueryAnalyticsResponse {
  totalQueries: number;
  zeroResultQueries: number;
  zeroResultRate: number;
  latency: QueryLatencyStats;
  profileCounts: Record<string, number>;
  topZeroResultQueries: ZeroResultQueryStat[];
  recentQueries: RecentQueryStat[];
  collectedAt: string;
}

export interface SubsystemError {
  subsystem: "crawler" | "cluster" | "analytics";
  message: string;
}

export interface StudioTelemetrySnapshot {
  timestamp: string;
  crawler: CrawlerOverview | null;
  cluster: ClusterOverview | null;
  analytics: QueryAnalyticsResponse | null;
  services: ServiceHealthItem[];
  errors: SubsystemError[];
}

export interface TelemetryHistoryPoint {
  timestamp: string;
  label: string;
  totalIndexedDocs: number;
  totalQueries: number;
  p50Ms: number;
  p95Ms: number;
  p99Ms: number;
  fetchedPages: number;
  probeP50Ms: number | null;
  probeP95Ms: number | null;
  manifestGeneration: number | null;
  shard0Lag: number | null;
  shard1Lag: number | null;
  shard2Lag: number | null;
  zeroResultQueries: number | null;
}
