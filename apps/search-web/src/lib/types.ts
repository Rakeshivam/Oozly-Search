export type RankingProfileName =
  | "FULL_COMPOSITE"
  | "BM25F_PHRASE_PROXIMITY"
  | "BM25F"
  | "BM25"
  | "TF_IDF";

export type PartialFailurePolicy = "ALLOW_PARTIAL" | "REQUIRE_ALL";

export type DatePreset = "any" | "24h" | "7d" | "30d" | "1y" | "custom";

export type ThemePreference = "system" | "light" | "dark";

export interface SearchExplanationComponent {
  signal?: string;
  name?: string;
  score?: number;
  weight?: number;
  weightedContribution?: number;
  description?: string;
  details?: string | SearchExplanationComponent[];
}

export interface SearchExplanationDto {
  docId?: string;
  totalScore?: number;
  rankingProfileName?: string;
  profile?: string;
  summary?: string;
  components?: SearchExplanationComponent[];
  [key: string]: unknown;
}

export interface CandidateHitDto {
  shardId: number;
  replicaId: string;
  docId: string;
  score: number;
  title: string;
  snippet: string;
  explanation?: SearchExplanationDto | null;
  url?: string | null;
  domain?: string | null;
  publishedAt?: string | null;
  source?: string | null;
}

export interface DistributedSearchResponse {
  queryId: string;
  query: string;
  topK: number;
  totalHits: number;
  partial: boolean;
  cancelled: boolean;
  expectedShards: number;
  respondedShards: number;
  failedShards: number[];
  failureReasons: Record<string, string>;
  tookMillis: number;
  hits: CandidateHitDto[];
  page: number;
  pageSize: number;
  totalPages: number;
  liveAugmented?: boolean;
  liveProviders?: string[];
  autoSeededCount?: number;
}

export interface SuggestItem {
  suggestion: string;
  source: string;
  frequency: number;
}

export interface SuggestResponse {
  query: string;
  suggestions: SuggestItem[];
  tookMillis: number;
  degraded?: boolean;
}

export interface SearchSettings {
  profile: RankingProfileName;
  pageSize: number;
  partialPolicy: PartialFailurePolicy;
  timeoutMs: number;
  explain: boolean;
  theme: ThemePreference;
}

export interface SearchQueryParams {
  q: string;
  page?: number;
  pageSize?: number;
  domain?: string;
  dateFrom?: string;
  dateTo?: string;
  profile?: RankingProfileName;
  partialPolicy?: PartialFailurePolicy;
  timeoutMs?: number;
  explain?: boolean;
  queryId?: string;
}

export const DEFAULT_SEARCH_SETTINGS: SearchSettings = {
  profile: "FULL_COMPOSITE",
  pageSize: 10,
  partialPolicy: "ALLOW_PARTIAL",
  timeoutMs: 3000,
  explain: true,
  theme: "system"
};
