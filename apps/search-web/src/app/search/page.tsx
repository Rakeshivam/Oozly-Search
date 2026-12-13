"use client";

import React, { Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import {
  AlertTriangle,
  RefreshCw,
  SearchX,
  ServerOff,
  SlidersHorizontal,
  XCircle
} from "lucide-react";
import { FiltersBar } from "@/components/FiltersBar";
import { OozlyLogo } from "@/components/OozlyLogo";
import { PaginationBar } from "@/components/PaginationBar";
import { ResultCard } from "@/components/ResultCard";
import { SearchBox } from "@/components/SearchBox";
import { useSearchSettings } from "@/components/SearchSettingsContext";
import { SearchSettingsModal } from "@/components/SearchSettingsModal";
import {
  cancelSearch,
  recordRecentSearch,
  SearchApiError,
  searchWeb
} from "@/lib/api-client";
import { extractDisplayHost, resolveDateRangeFromPreset } from "@/lib/sanitize";
import type { DatePreset, DistributedSearchResponse } from "@/lib/types";

function ResultsSkeleton() {
  return (
    <div className="space-y-3.5" aria-busy="true" aria-label="Loading search results">
      {[0, 1, 2, 3].map((idx) => (
        <div
          key={idx}
          className="animate-pulse rounded-2xl border p-5"
          style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
        >
          <div className="mb-2 h-3 w-48 rounded" style={{ backgroundColor: "var(--bg-subtle)" }} />
          <div className="mb-2 h-5 w-3/4 rounded" style={{ backgroundColor: "var(--bg-hover)" }} />
          <div className="h-3.5 w-full rounded" style={{ backgroundColor: "var(--bg-subtle)" }} />
          <div className="mt-1.5 h-3.5 w-5/6 rounded" style={{ backgroundColor: "var(--bg-subtle)" }} />
        </div>
      ))}
    </div>
  );
}

function SearchResultsInner() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const { settings, setSettingsOpen } = useSearchSettings();

  const query = searchParams.get("q") ?? "";
  const page = Math.max(1, Number.parseInt(searchParams.get("page") ?? "1", 10) || 1);
  const domain = searchParams.get("domain") ?? "";
  const datePreset = (searchParams.get("datePreset") as DatePreset | null) ?? "any";
  const customDateFrom = searchParams.get("from") ?? "";
  const customDateTo = searchParams.get("to") ?? "";

  const [data, setData] = useState<DistributedSearchResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<{ message: string; code: string; status?: number } | null>(
    null
  );
  const [activeQueryId, setActiveQueryId] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const abortRef = useRef<AbortController | null>(null);

  const updateUrlParams = useCallback(
    (updates: Record<string, string | null>) => {
      const next = new URLSearchParams(searchParams.toString());
      for (const [k, v] of Object.entries(updates)) {
        if (v === null || v === "") {
          next.delete(k);
        } else {
          next.set(k, v);
        }
      }
      router.push(`/search?${next.toString()}`);
    },
    [router, searchParams]
  );

  useEffect(() => {
    const trimmed = query.trim();
    if (!trimmed) {
      setData(null);
      setError(null);
      return;
    }

    recordRecentSearch(trimmed);

    abortRef.current?.abort();
    const ctrl = new AbortController();
    abortRef.current = ctrl;

    const generatedId =
      typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
        ? crypto.randomUUID()
        : `q-${Date.now()}`;
    setActiveQueryId(generatedId);
    setLoading(true);
    setError(null);

    const { dateFrom, dateTo } = resolveDateRangeFromPreset(
      datePreset,
      customDateFrom,
      customDateTo
    );

    searchWeb(
      {
        q: trimmed,
        page,
        pageSize: settings.pageSize,
        domain: domain.trim() || undefined,
        dateFrom,
        dateTo,
        profile: settings.profile,
        partialPolicy: settings.partialPolicy,
        timeoutMs: settings.timeoutMs,
        explain: settings.explain,
        queryId: generatedId
      },
      ctrl.signal
    )
      .then((res) => {
        setData(res);
        setLoading(false);
        setActiveQueryId(null);
      })
      .catch((err) => {
        if (err instanceof DOMException && err.name === "AbortError") {
          return;
        }
        if (err instanceof Error && err.name === "AbortError") {
          return;
        }
        if (err instanceof SearchApiError) {
          setError({ message: err.message, code: err.code, status: err.status });
        } else {
          setError({
            message: err instanceof Error ? err.message : "Unexpected search failure",
            code: "NETWORK_ERROR"
          });
        }
        setLoading(false);
        setActiveQueryId(null);
      });

    return () => {
      ctrl.abort();
    };
  }, [
    query,
    page,
    domain,
    datePreset,
    customDateFrom,
    customDateTo,
    settings.pageSize,
    settings.profile,
    settings.partialPolicy,
    settings.timeoutMs,
    settings.explain,
    reloadNonce
  ]);

  const suggestedDomains = useMemo(() => {
    if (!data?.hits) {
      return [];
    }
    const hosts = new Set<string>();
    for (const h of data.hits) {
      const host = extractDisplayHost(h.url, h.domain);
      if (host !== "indexed-document") {
        hosts.add(host);
      }
    }
    return Array.from(hosts);
  }, [data]);

  const handleCancelInFlight = async () => {
    const qid = activeQueryId;
    abortRef.current?.abort();
    setLoading(false);
    setActiveQueryId(null);
    if (qid) {
      await cancelSearch(qid);
    }
  };

  return (
    <div className="min-h-screen flex flex-col">
      <header
        className="sticky top-0 z-30 border-b backdrop-blur-md"
        style={{
          backgroundColor: "color-mix(in srgb, var(--bg-canvas) 92%, transparent)",
          borderColor: "var(--border-hairline)"
        }}
      >
        <div className="mx-auto flex max-w-5xl flex-wrap items-center gap-3 px-4 py-3 sm:px-6">
          <Link href="/" aria-label="Return to Oozly Search home" className="shrink-0">
            <OozlyLogo size="sm" />
          </Link>

          <div className="flex-1 min-w-[230px]">
            <SearchBox
              initialValue={query}
              size="compact"
              onSubmitQuery={(nextQuery) =>
                updateUrlParams({
                  q: nextQuery,
                  page: "1"
                })
              }
            />
          </div>

          <button
            type="button"
            onClick={() => setSettingsOpen(true)}
            className="inline-flex items-center gap-1.5 rounded-xl border px-3 py-2 text-xs font-medium transition-colors hover:opacity-80"
            style={{
              backgroundColor: "var(--bg-surface)",
              borderColor: "var(--border-hairline)",
              color: "var(--ink-secondary)"
            }}
          >
            <SlidersHorizontal className="h-3.5 w-3.5" />
            <span className="hidden sm:inline">Settings</span>
          </button>
        </div>
      </header>

      <main className="mx-auto w-full max-w-5xl flex-1 px-4 py-5 sm:px-6 space-y-4">
        <FiltersBar
          domain={domain}
          datePreset={datePreset}
          customDateFrom={customDateFrom}
          customDateTo={customDateTo}
          suggestedDomains={suggestedDomains}
          onApplyDomain={(nextDomain) =>
            updateUrlParams({ domain: nextDomain || null, page: "1" })
          }
          onSelectDatePreset={(preset, from, to) =>
            updateUrlParams({
              datePreset: preset === "any" ? null : preset,
              from: preset === "custom" && from ? from : null,
              to: preset === "custom" && to ? to : null,
              page: "1"
            })
          }
          onClearAll={() =>
            updateUrlParams({ domain: null, datePreset: null, from: null, to: null, page: "1" })
          }
        />

        {/* Execution metadata bar */}
        {query.trim() && (
          <div
            className="flex flex-wrap items-center justify-between gap-2 px-1 text-xs"
            style={{ color: "var(--ink-muted)" }}
          >
            {loading ? (
              <div className="flex items-center gap-3">
                <span>Querying distributed shards ({settings.profile})…</span>
                <button
                  type="button"
                  onClick={handleCancelInFlight}
                  className="inline-flex items-center gap-1 rounded-lg border px-2 py-0.5 text-[11px] font-medium"
                  style={{
                    borderColor: "var(--border-strong)",
                    color: "var(--ink-secondary)"
                  }}
                >
                  <XCircle className="h-3 w-3" />
                  Cancel
                </button>
              </div>
            ) : data ? (
              <div className="flex flex-wrap items-center gap-3">
                <span>
                  About <strong>{data.totalHits.toLocaleString()}</strong> results ({data.tookMillis}{" "}
                  ms)
                </span>
                <span className="font-mono-code text-[11px]">
                  {data.respondedShards}/{data.expectedShards} shards
                </span>
                <span className="rounded-md px-2 py-0.5 font-mono-code text-[11px]" style={{ backgroundColor: "var(--bg-subtle)" }}>
                  {settings.profile}
                </span>
                {data.liveAugmented && (
                  <span
                    className="rounded-md px-2 py-0.5 text-[11px]"
                    style={{ backgroundColor: "var(--bg-subtle)", color: "var(--accent-primary)" }}
                  >
                    + Live Web ({data.liveProviders?.join(", ") || "web"})
                    {data.autoSeededCount && data.autoSeededCount > 0
                      ? ` · queued ${data.autoSeededCount} URLs to Oozly Crawler`
                      : ""}
                  </span>
                )}
              </div>
            ) : (
              <span />
            )}
          </div>
        )}

        {/* Partial failure alert */}
        {data?.partial && (
          <div
            className="flex items-start gap-2.5 rounded-2xl border p-3.5 text-xs"
            style={{
              backgroundColor: "var(--warn-bg)",
              borderColor: "var(--warn-border)",
              color: "var(--warn-ink)"
            }}
          >
            <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
            <div>
              <p className="font-semibold">
                Partial Shard Results ({data.respondedShards}/{data.expectedShards} shards responded)
              </p>
              <p className="mt-0.5">
                Unavailable shards: {data.failedShards.join(", ")}. Results shown satisfy policy{" "}
                <code className="font-mono-code">{settings.partialPolicy}</code>.
              </p>
            </div>
          </div>
        )}

        {/* Main states */}
        {!query.trim() ? (
          <div
            className="rounded-2xl border p-8 text-center"
            style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
          >
            <p className="text-sm font-medium">Enter a query above to search Oozly&apos;s index.</p>
          </div>
        ) : loading ? (
          <ResultsSkeleton />
        ) : error ? (
          <div
            className="rounded-2xl border p-6"
            style={{
              backgroundColor: "var(--err-bg)",
              borderColor: "var(--err-border)",
              color: "var(--err-ink)"
            }}
          >
            <div className="flex items-start gap-3">
              <ServerOff className="h-5 w-5 shrink-0 mt-0.5" />
              <div className="flex-1">
                <h2 className="text-sm font-semibold">Search Request Failed ({error.code})</h2>
                <p className="mt-1 text-xs leading-relaxed">{error.message}</p>
                <div className="mt-4 flex flex-wrap gap-2">
                  <button
                    type="button"
                    onClick={() => setReloadNonce((n) => n + 1)}
                    className="inline-flex items-center gap-1.5 rounded-xl px-3.5 py-2 text-xs font-semibold text-white"
                    style={{ backgroundColor: "var(--accent-primary)" }}
                  >
                    <RefreshCw className="h-3.5 w-3.5" />
                    Retry Query
                  </button>
                  {settings.partialPolicy === "REQUIRE_ALL" && (
                    <button
                      type="button"
                      onClick={() => setSettingsOpen(true)}
                      className="rounded-xl border px-3 py-2 text-xs font-medium"
                      style={{ borderColor: "var(--err-border)" }}
                    >
                      Adjust Partial Failure Policy
                    </button>
                  )}
                </div>
              </div>
            </div>
          </div>
        ) : data && data.hits.length === 0 ? (
          <div
            className="rounded-2xl border p-8 text-center"
            style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
          >
            <SearchX className="mx-auto mb-3 h-8 w-8" style={{ color: "var(--ink-muted)" }} />
            <h2 className="text-base font-semibold">No matching documents found</h2>
            <p className="mx-auto mt-1 max-w-md text-xs leading-relaxed" style={{ color: "var(--ink-muted)" }}>
              No indexed documents matched <span className="font-semibold">&ldquo;{query}&rdquo;</span>
              {domain ? ` within domain "${domain}"` : ""}. Try broader terms or clear active filters.
            </p>
            {(domain || datePreset !== "any") && (
              <button
                type="button"
                onClick={() =>
                  updateUrlParams({
                    domain: null,
                    datePreset: null,
                    from: null,
                    to: null,
                    page: "1"
                  })
                }
                className="mt-4 rounded-xl px-4 py-2 text-xs font-semibold text-white"
                style={{ backgroundColor: "var(--accent-primary)" }}
              >
                Clear Active Filters
              </button>
            )}
          </div>
        ) : data ? (
          <>
            <div className="space-y-3.5">
              {data.hits.map((hit) => (
                <ResultCard
                  key={`${hit.shardId}-${hit.docId}`}
                  hit={hit}
                  query={query}
                  onFilterDomain={(d) => updateUrlParams({ domain: d, page: "1" })}
                />
              ))}
            </div>
            <PaginationBar
              page={data.page || page}
              totalPages={data.totalPages}
              totalHits={data.totalHits}
              pageSize={data.pageSize || settings.pageSize}
              onPageChange={(nextPage) => updateUrlParams({ page: String(nextPage) })}
            />
          </>
        ) : null}
      </main>

      <SearchSettingsModal />
    </div>
  );
}

export default function SearchPage() {
  return (
    <Suspense fallback={<div className="mx-auto max-w-5xl p-6 text-sm">Loading Oozly Search…</div>}>
      <SearchResultsInner />
    </Suspense>
  );
}
