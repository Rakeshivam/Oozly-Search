"use client";

import { useEffect, useState } from "react";
import { clearRecentSearches } from "@/lib/api-client";
import type { PartialFailurePolicy, RankingProfileName } from "@/lib/types";
import { useSearchSettings } from "./SearchSettingsContext";

const RANKING_PROFILES: Array<{ value: RankingProfileName; label: string }> = [
  { value: "FULL_COMPOSITE", label: "Balanced" },
  { value: "BM25F_PHRASE_PROXIMITY", label: "Phrase & proximity" },
  { value: "BM25F", label: "Field weighted" },
  { value: "BM25", label: "Classic BM25" },
  { value: "TF_IDF", label: "Term frequency" }
];

export function SearchSettingsModal() {
  const { settings, updateSettings, settingsOpen, setSettingsOpen } = useSearchSettings();
  const [draft, setDraft] = useState(settings);
  const [historyCleared, setHistoryCleared] = useState(false);

  useEffect(() => {
    if (settingsOpen) {
      setDraft(settings);
      setHistoryCleared(false);
    }
  }, [settingsOpen, settings]);

  useEffect(() => {
    if (!settingsOpen) {
      return;
    }
    const handleEsc = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setSettingsOpen(false);
      }
    };
    window.addEventListener("keydown", handleEsc);
    return () => window.removeEventListener("keydown", handleEsc);
  }, [settingsOpen, setSettingsOpen]);

  if (!settingsOpen) {
    return null;
  }

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-[#0f172a]/32 p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="oozly-settings-title"
      onClick={(e) => {
        if (e.target === e.currentTarget) {
          setSettingsOpen(false);
        }
      }}
    >
      <div className="w-full max-w-[524px] overflow-hidden rounded-[22px] border border-[#e5e7eb] bg-white shadow-[0px_16px_48px_0px_rgba(15,23,42,0.22)]">
        {/* Header */}
        <div className="flex items-start gap-[12px] px-[24px] py-[22px]">
          <div className="flex size-[38px] shrink-0 items-center justify-center rounded-[11px] bg-[#edf4ff]">
            <div className="relative size-[20px]">
              <img
                alt=""
                className="block max-w-none size-full"
                src="/search-assets/icon-modal-gear.svg"
              />
            </div>
          </div>

          <div className="min-w-0 flex-1">
            <h2
              id="oozly-settings-title"
              className="text-[24px] font-bold leading-[33px] tracking-[-0.5px] text-[#0f172a]"
            >
              Search settings
            </h2>
            <p className="mt-[3px] text-[13px] font-normal leading-[18px] text-[#536176]">
              Make Oozly Search work the way you do.
            </p>
          </div>

          <button
            type="button"
            aria-label="Close settings"
            onClick={() => setSettingsOpen(false)}
            className="flex size-[31px] shrink-0 cursor-pointer items-center justify-center rounded-full hover:bg-[#f8fafc]"
          >
            <div className="relative size-[19px]">
              <img
                alt=""
                className="block max-w-none size-full"
                src="/search-assets/icon-modal-close.svg"
              />
            </div>
          </button>
        </div>

        <div className="h-px w-full bg-[#e5e7eb]" />

        {/* Preferences */}
        <div className="flex flex-col gap-[16px] px-[24px] py-[20px]">
          {/* Ranking profile */}
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-[10px] sm:gap-[13px]">
            <div className="min-w-0 flex-1">
              <label
                htmlFor="settings-ranking-profile"
                className="block text-[13px] font-semibold leading-[18px] text-[#0f172a]"
              >
                Ranking profile
              </label>
              <p className="mt-[3px] text-[12px] font-normal leading-[17px] text-[#536176]">
                Choose how Oozly orders your results.
              </p>
            </div>
            <div className="relative w-full sm:w-[168px] shrink-0">
              <select
                id="settings-ranking-profile"
                value={draft.profile}
                onChange={(e) =>
                  setDraft({ ...draft, profile: e.target.value as RankingProfileName })
                }
                className="h-[36px] w-full cursor-pointer appearance-none rounded-[8px] border border-[#e5e7eb] bg-white pl-[11px] pr-[30px] text-[12px] font-medium leading-[17px] text-[#0f172a] outline-none focus:border-[#81abf4]"
              >
                {RANKING_PROFILES.map((p) => (
                  <option key={p.value} value={p.value}>
                    {p.label}
                  </option>
                ))}
              </select>
              <div className="pointer-events-none absolute right-[11px] top-1/2 -translate-y-1/2 size-[14px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-modal-down.svg"
                />
              </div>
            </div>
          </div>

          {/* Results per page */}
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-[10px] sm:gap-[13px]">
            <div className="min-w-0 flex-1">
              <label
                htmlFor="settings-results-per-page"
                className="block text-[13px] font-semibold leading-[18px] text-[#0f172a]"
              >
                Results per page
              </label>
              <p className="mt-[3px] text-[12px] font-normal leading-[17px] text-[#536176]">
                Set how many results appear on each page.
              </p>
            </div>
            <div className="relative w-full sm:w-[168px] shrink-0">
              <select
                id="settings-results-per-page"
                value={draft.pageSize}
                onChange={(e) => setDraft({ ...draft, pageSize: Number(e.target.value) })}
                className="h-[36px] w-full cursor-pointer appearance-none rounded-[8px] border border-[#e5e7eb] bg-white pl-[11px] pr-[30px] text-[12px] font-medium leading-[17px] text-[#0f172a] outline-none focus:border-[#81abf4]"
              >
                <option value={10}>10 results</option>
                <option value={20}>20 results</option>
                <option value={30}>30 results</option>
              </select>
              <div className="pointer-events-none absolute right-[11px] top-1/2 -translate-y-1/2 size-[14px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-modal-down.svg"
                />
              </div>
            </div>
          </div>

          {/* Shard policy */}
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-[10px] sm:gap-[13px]">
            <div className="min-w-0 flex-1">
              <label
                htmlFor="settings-shard-policy"
                className="block text-[13px] font-semibold leading-[18px] text-[#0f172a]"
              >
                Shard policy
              </label>
              <p className="mt-[3px] text-[12px] font-normal leading-[17px] text-[#536176]">
                If a search server is slow or offline.
              </p>
            </div>
            <div className="relative w-full sm:w-[186px] shrink-0">
              <select
                id="settings-shard-policy"
                value={draft.partialPolicy}
                onChange={(e) =>
                  setDraft({
                    ...draft,
                    partialPolicy: e.target.value as PartialFailurePolicy
                  })
                }
                className="h-[36px] w-full cursor-pointer appearance-none rounded-[8px] border border-[#e5e7eb] bg-white pl-[11px] pr-[30px] text-[12px] font-medium leading-[17px] text-[#0f172a] outline-none focus:border-[#81abf4]"
              >
                <option value="ALLOW_PARTIAL">Show available results</option>
                <option value="REQUIRE_ALL">Require all 3 shards</option>
              </select>
              <div className="pointer-events-none absolute right-[11px] top-1/2 -translate-y-1/2 size-[14px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-modal-down.svg"
                />
              </div>
            </div>
          </div>

          <div className="h-px w-full bg-[#e5e7eb]" />

          {/* Explain results toggle */}
          <div className="flex items-center justify-between gap-[12px]">
            <div className="min-w-0 flex-1">
              <span className="block text-[13px] font-semibold leading-[18px] text-[#0f172a]">
                Explain results
              </span>
              <p className="mt-[3px] text-[12px] font-normal leading-[17px] text-[#536176]">
                Show score details under each result.
              </p>
            </div>
            <button
              type="button"
              role="switch"
              aria-checked={draft.explain}
              aria-label="Explain results"
              onClick={() => setDraft({ ...draft, explain: !draft.explain })}
              className={`flex h-[22px] w-[38px] shrink-0 cursor-pointer items-center rounded-[20px] px-[3px] transition-colors ${
                draft.explain ? "justify-end bg-[#1763cc]" : "justify-start bg-[#cbd5e1]"
              }`}
            >
              <span className="size-[16px] rounded-[10px] bg-white shadow-xs" />
            </button>
          </div>
        </div>

        <div className="h-px w-full bg-[#e5e7eb]" />

        {/* Footer */}
        <div className="flex items-center justify-between gap-2 px-[24px] py-[14px]">
          <button
            type="button"
            onClick={() => {
              clearRecentSearches();
              setHistoryCleared(true);
            }}
            className="cursor-pointer text-[12px] font-medium text-[#536176] hover:text-[#0f172a]"
          >
            {historyCleared ? "Recent searches cleared" : "Clear recent searches"}
          </button>

          <div className="flex items-center gap-[8px]">
            <button
              type="button"
              onClick={() => setSettingsOpen(false)}
              className="flex h-[39px] cursor-pointer items-center rounded-[22px] border border-[#e5e7eb] bg-white px-[15px] text-[13px] font-semibold leading-[18px] text-[#0f172a] hover:bg-[#f8fafc]"
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => {
                updateSettings(draft);
                setSettingsOpen(false);
              }}
              className="flex h-[39px] cursor-pointer items-center rounded-[22px] bg-[#1763cc] px-[15px] text-[13px] font-semibold leading-[18px] text-white hover:bg-[#1556b3]"
            >
              Save settings
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
