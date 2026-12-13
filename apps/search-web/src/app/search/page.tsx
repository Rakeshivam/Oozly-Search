"use client";

import React, { Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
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

function ResultsSkeleton({ onCancel }: { onCancel?: () => void }) {
  const widths = [
    { site: "w-[84px]", url: "w-[137px]", title: "w-[289px]", s1: "w-[513px]", s2: "w-[421px]" },
    { site: "w-[95px]", url: "w-[128px]", title: "w-[309px]", s1: "w-[496px]", s2: "w-[399px]" },
    { site: "w-[106px]", url: "w-[119px]", title: "w-[329px]", s1: "w-[479px]", s2: "w-[377px]" }
  ];

  return (
    <div className="flex w-full flex-col gap-[13px]" aria-busy="true" aria-label="Loading search results">
      <div className="flex items-center justify-between gap-2">
        <p className="text-[13px] font-normal leading-[18px] text-[#536176]">
          Finding results…
        </p>
        {onCancel && (
          <button
            type="button"
            onClick={onCancel}
            className="cursor-pointer rounded-[20px] border border-[#e5e7eb] bg-white px-2.5 py-1 text-[11px] font-medium text-[#536176] hover:bg-[#f8fafc]"
          >
            Cancel
          </button>
        )}
      </div>

      {widths.map((w, idx) => (
        <div
          key={idx}
          className="animate-pulse flex w-full flex-col gap-[10px] rounded-[14px] border border-[#e5e7eb] bg-white px-[19px] py-[18px]"
        >
          <div className="flex items-center gap-[9px]">
            <div className="size-[20px] shrink-0 rounded-[5px] bg-[#e8edf3]" />
            <div className="flex flex-col gap-[5px]">
              <div className={`h-[8px] rounded-[4px] bg-[#e8edf3] ${w.site}`} />
              <div className={`h-[7px] rounded-[4px] bg-[#eef1f5] ${w.url}`} />
            </div>
          </div>
          <div className={`h-[16px] max-w-full rounded-[5px] bg-[#e8edf3] ${w.title}`} />
          <div className={`h-[9px] max-w-full rounded-[5px] bg-[#eef1f5] ${w.s1}`} />
          <div className={`h-[9px] max-w-full rounded-[5px] bg-[#eef1f5] ${w.s2}`} />
          <div className="flex items-center justify-between pt-0.5">
            <div className="h-[8px] w-[75px] rounded-[4px] bg-[#eef1f5]" />
            <div className="h-[18px] w-[80px] rounded-[12px] bg-[#eef1f5]" />
          </div>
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
    <div className="flex min-h-screen flex-col bg-[#fafafa]">
      {/* Sticky Search Chrome */}
      <header className="sticky top-0 z-30 border-b border-[#e5e7eb] bg-white">
        <div className="mx-auto flex h-[65px] sm:h-[71px] w-full max-w-[1440px] items-center gap-[10px] px-[16px] sm:px-[44px] md:grid md:grid-cols-[1fr_minmax(0,640px)_1fr] md:gap-4">
          <Link
            href="/"
            aria-label="Return to Oozly Search home"
            className="shrink-0 justify-self-start"
          >
            <OozlyLogo size="sm" variant="search" hideWordmarkOnMobile />
          </Link>

          <div className="min-w-0 flex-1 md:w-full">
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
            aria-label="Search settings"
            onClick={() => setSettingsOpen(true)}
            className="inline-flex h-[40px] shrink-0 cursor-pointer items-center justify-center gap-[7px] justify-self-end rounded-full px-[7px] md:px-[10px] py-[9px] text-[13px] font-medium leading-[18px] text-[#536176] transition-colors hover:bg-[#f8fafc] hover:text-[#0f172a]"
          >
            <div className="relative size-[20px] shrink-0 overflow-hidden" aria-hidden="true">
              <div className="absolute inset-[12.5%]">
                <div className="absolute inset-[-4.58%]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/icon-header-gear.svg"
                  />
                </div>
              </div>
            </div>
            <span className="hidden md:inline">Settings</span>
          </button>
        </div>

        {/* Filter Strip aligned to 640px results column */}
        <div className="mx-auto flex min-h-[55px] w-full max-w-[640px] flex-col justify-center px-[16px] md:px-0">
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
        </div>
      </header>

      {/* Main Centered Results Stack */}
      <main className="mx-auto flex w-full max-w-[640px] flex-1 flex-col gap-[12px] px-[16px] md:px-0 pt-[17px] sm:pt-[22px] pb-[48px]">
        {!query.trim() ? (
          <div className="rounded-[16px] border border-[#e5e7eb] bg-white px-6 py-10 text-center">
            <p className="text-[14px] font-medium text-[#536176]">
              Enter a search query above to explore results with Oozly.
            </p>
          </div>
        ) : loading ? (
          <ResultsSkeleton onCancel={handleCancelInFlight} />
        ) : error ? (
          <div className="flex w-full flex-col gap-[13px]">
            <p className="text-[13px] font-normal leading-[18px] text-[#536176]">
              Search unavailable
            </p>
            <div className="flex w-full flex-col items-center gap-[12px] rounded-[16px] border border-[#e5e7eb] bg-white px-[24px] sm:px-[44px] py-[37px]">
              {/* Error Illustration */}
              <div className="relative h-[112px] w-[176px] shrink-0 overflow-hidden" aria-hidden="true">
                <div className="absolute inset-[15%_26.45%_15%_26.49%]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/illu-error-paper.svg"
                  />
                </div>
                <div className="absolute bottom-1/4 left-[20.97%] right-[20.79%] top-[39.29%]">
                  <div className="absolute inset-[-5%_-1.95%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-error-cable.svg"
                    />
                  </div>
                </div>
                <div className="absolute inset-[35.71%_53.41%_53.57%_34.66%]">
                  <div className="absolute inset-[-8.33%_-7.14%_-8.33%_-4.76%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-error-left.svg"
                    />
                  </div>
                </div>
                <div className="absolute inset-[33.93%_34.09%_55.36%_56.82%]">
                  <div className="absolute inset-[-8.33%_-6.25%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-error-right.svg"
                    />
                  </div>
                </div>
                <div className="absolute inset-[22.32%_44.89%_63.39%_48.3%]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/illu-error-int.svg"
                  />
                </div>
              </div>

              <div className="flex w-full flex-col items-center gap-[7px]">
                <h2 className="text-center text-[24px] sm:text-[27px] font-bold leading-[32px] sm:leading-[37px] tracking-[-0.7px] text-[#0f172a]">
                  Search couldn’t load
                </h2>
                <p className="max-w-[440px] text-center text-[14px] font-normal leading-[19px] text-[#536176]">
                  We couldn’t connect to search right now. Your query is still here; try again in a
                  moment.
                </p>
                <p className="font-mono-code text-[11px] text-[#667386]">{error.code}</p>
              </div>

              <div className="flex flex-wrap items-center justify-center gap-2 pt-[5px]">
                <button
                  type="button"
                  onClick={() => setReloadNonce((n) => n + 1)}
                  className="inline-flex h-[39px] cursor-pointer items-center gap-[7px] rounded-[22px] bg-[#1763cc] px-[15px] text-[13px] font-semibold leading-[18px] text-white transition-colors hover:bg-[#1556b3]"
                >
                  <div className="relative size-[16px] shrink-0">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/icon-retry.svg"
                    />
                  </div>
                  <span>Try again</span>
                </button>
                {settings.partialPolicy === "REQUIRE_ALL" && (
                  <button
                    type="button"
                    onClick={() => setSettingsOpen(true)}
                    className="inline-flex h-[39px] cursor-pointer items-center rounded-[22px] border border-[#e5e7eb] bg-white px-[15px] text-[13px] font-semibold text-[#0f172a] hover:bg-[#f8fafc]"
                  >
                    Adjust shard policy
                  </button>
                )}
              </div>
            </div>
          </div>
        ) : data && data.hits.length === 0 ? (
          <div className="flex w-full flex-col gap-[13px]">
            <p className="text-[13px] font-normal leading-[18px] text-[#536176]">0 results</p>
            <div className="flex w-full flex-col items-center gap-[12px] rounded-[16px] border border-[#e5e7eb] bg-white px-[24px] sm:px-[44px] py-[37px]">
              {/* Empty-state Illustration */}
              <div className="relative h-[112px] w-[176px] shrink-0 overflow-hidden" aria-hidden="true">
                <div className="absolute inset-[29.38%_43.69%_20.09%_28.13%]">
                  <div className="absolute inset-[-1.32%_-1.51%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-no-results-back.svg"
                    />
                  </div>
                </div>
                <div className="absolute inset-[26.77%_39.88%_24.27%_33.06%]">
                  <div className="absolute inset-[-1.37%_-1.57%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-no-results-front.svg"
                    />
                  </div>
                </div>
                <div className="absolute inset-[22.32%_27.71%_22.74%_39.2%]">
                  <div className="absolute inset-[-1.22%_-1.29%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/illu-no-results-mag.svg"
                    />
                  </div>
                </div>
                <div className="absolute bottom-[67.86%] left-[68.18%] right-1/4 top-[19.64%]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/illu-no-results-star.svg"
                  />
                </div>
                <div className="absolute inset-[62.5%_73.86%_32.14%_22.73%]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/illu-no-results-dot.svg"
                  />
                </div>
              </div>

              <div className="flex w-full flex-col items-center gap-[7px]">
                <h2 className="text-center text-[24px] sm:text-[27px] font-bold leading-[32px] sm:leading-[37px] tracking-[-0.7px] text-[#0f172a]">
                  No results found
                </h2>
                <p className="max-w-[440px] text-center text-[14px] font-normal leading-[19px] text-[#536176]">
                  No matches for “{query}”
                  {domain ? ` in ${domain}` : ""}. Try broader keywords or remove a filter.
                </p>
              </div>

              <div className="flex flex-wrap items-center justify-center gap-2 pt-[5px]">
                <button
                  type="button"
                  onClick={() => {
                    const input = document.querySelector<HTMLInputElement>(
                      'input[role="combobox"]'
                    );
                    input?.focus();
                    input?.select();
                  }}
                  className="inline-flex h-[39px] cursor-pointer items-center rounded-[22px] border border-[#e5e7eb] bg-white px-[15px] text-[13px] font-semibold leading-[18px] text-[#0f172a] hover:bg-[#f8fafc]"
                >
                  Edit search
                </button>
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
                    className="inline-flex h-[39px] cursor-pointer items-center rounded-[22px] bg-[#1763cc] px-[15px] text-[13px] font-semibold leading-[18px] text-white hover:bg-[#1556b3]"
                  >
                    Clear filters
                  </button>
                )}
              </div>
            </div>
          </div>
        ) : data ? (
          <>
            <div className="flex flex-wrap items-center justify-between gap-2 text-[13px] font-normal leading-[18px] text-[#536176]">
              <span>
                {data.partial && data.respondedShards > 0
                  ? "Showing available results"
                  : `About ${data.totalHits.toLocaleString()} results in ${(Math.max(10, data.tookMillis) / 1000).toFixed(2)}s`}
              </span>
              {data.liveAugmented && (
                <span className="text-[11px] font-medium text-[#536176]">
                  Includes live web
                  {data.autoSeededCount && data.autoSeededCount > 0
                    ? ` · ${data.autoSeededCount} queued to index`
                    : ""}
                </span>
              )}
            </div>

            {/* Partial failure alert */}
            {data.partial && (data.failedShards?.length ?? 0) > 0 && (
              data.respondedShards === 0 && data.liveAugmented ? (
                <div className="flex w-full items-center gap-[10px] rounded-[11px] border border-[#d9e8ff] bg-[#edf4ff] px-[13px] py-[10px] text-[12px] text-[#175fbe]">
                  <span className="font-semibold">Live Web mode:</span>
                  <span>Local index shards are offline; showing web results.</span>
                </div>
              ) : (
                <div className="flex w-full items-start gap-[10px] rounded-[11px] border border-[#f2d592] bg-[#fffbeb] px-[13px] py-[12px]">
                  <div className="relative size-[19px] shrink-0 overflow-hidden" aria-hidden="true">
                    <div className="absolute inset-[16.47%_11.96%_16.67%_11.96%]">
                      <div className="absolute inset-[-5.14%_-4.52%]">
                        <img
                          alt=""
                          className="block max-w-none size-full"
                          src="/search-assets/icon-alert-warning.svg"
                        />
                      </div>
                    </div>
                  </div>
                  <div className="min-w-0 flex-1 text-[13px] leading-[18px]">
                    <p className="font-semibold text-[#85460d]">Some results may be missing</p>
                    <p className="mt-[3px] font-normal text-[#744517]">
                      {data.respondedShards}/{data.expectedShards} search shards responded. You can still browse these results.
                    </p>
                  </div>
                </div>
              )
            )}

            <div className="flex w-full flex-col gap-[12px]">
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
    <Suspense
      fallback={
        <div className="mx-auto max-w-[640px] px-4 py-8 text-[13px] text-[#536176]">
          Loading Oozly Search…
        </div>
      }
    >
      <SearchResultsInner />
    </Suspense>
  );
}
