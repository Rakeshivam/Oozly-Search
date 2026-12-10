"use client";

import React from "react";
import { RotateCcw, SlidersHorizontal, Trash2, X } from "lucide-react";
import { clearRecentSearches } from "@/lib/api-client";
import type {
  PartialFailurePolicy,
  RankingProfileName,
  ThemePreference
} from "@/lib/types";
import { useSearchSettings } from "./SearchSettingsContext";

const RANKING_PROFILES: Array<{ value: RankingProfileName; label: string; desc: string }> = [
  {
    value: "FULL_COMPOSITE",
    label: "Full Composite (Default)",
    desc: "BM25F fields + phrase/proximity boost + freshness + authority signals"
  },
  {
    value: "BM25F_PHRASE_PROXIMITY",
    label: "BM25F + Phrase Proximity",
    desc: "Field-weighted BM25F combined with tight window term proximity"
  },
  { value: "BM25F", label: "BM25F Multi-Field", desc: "Weighted scoring across title, headings, and body" },
  { value: "BM25", label: "Classic BM25", desc: "Okapi BM25 ranking with global corpus IDF" },
  { value: "TF_IDF", label: "Baseline TF-IDF", desc: "Traditional term frequency / inverse document frequency" }
];

export function SearchSettingsModal() {
  const { settings, updateSettings, resetSettings, settingsOpen, setSettingsOpen } =
    useSearchSettings();

  if (!settingsOpen) {
    return null;
  }

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-4 backdrop-blur-[2px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="search-settings-title"
      onClick={() => setSettingsOpen(false)}
    >
      <div
        className="max-h-[90vh] w-full max-w-lg overflow-y-auto rounded-2xl border p-6"
        style={{
          backgroundColor: "var(--bg-surface)",
          borderColor: "var(--border-hairline)",
          boxShadow: "var(--shadow-popover)"
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="mb-5 flex items-center justify-between">
          <div className="flex items-center gap-2.5">
            <SlidersHorizontal className="h-5 w-5" style={{ color: "var(--accent-primary)" }} />
            <h2 id="search-settings-title" className="text-lg font-semibold">
              Oozly Search Settings
            </h2>
          </div>
          <button
            type="button"
            onClick={() => setSettingsOpen(false)}
            aria-label="Close settings"
            className="rounded-lg p-1.5 transition-colors hover:opacity-75"
            style={{ color: "var(--ink-muted)" }}
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <div className="space-y-5 text-sm">
          <div>
            <label className="mb-1.5 block font-medium">Ranking Algorithm Profile</label>
            <select
              value={settings.profile}
              onChange={(e) =>
                updateSettings({ ...settings, profile: e.target.value as RankingProfileName })
              }
              className="w-full rounded-xl border px-3 py-2.5 outline-none"
              style={{
                backgroundColor: "var(--bg-subtle)",
                borderColor: "var(--border-strong)",
                color: "var(--ink-primary)"
              }}
            >
              {RANKING_PROFILES.map((item) => (
                <option key={item.value} value={item.value}>
                  {item.label}
                </option>
              ))}
            </select>
            <p className="mt-1.5 text-xs" style={{ color: "var(--ink-muted)" }}>
              {RANKING_PROFILES.find((p) => p.value === settings.profile)?.desc}
            </p>
          </div>

          <div className="grid grid-cols-2 gap-4">
            <div>
              <label className="mb-1.5 block font-medium">Results per Page</label>
              <select
                value={settings.pageSize}
                onChange={(e) =>
                  updateSettings({ ...settings, pageSize: Number(e.target.value) })
                }
                className="w-full rounded-xl border px-3 py-2 outline-none"
                style={{
                  backgroundColor: "var(--bg-subtle)",
                  borderColor: "var(--border-strong)",
                  color: "var(--ink-primary)"
                }}
              >
                <option value={10}>10 results</option>
                <option value={20}>20 results</option>
                <option value={30}>30 results</option>
              </select>
            </div>

            <div>
              <label className="mb-1.5 block font-medium">Query Timeout Budget</label>
              <select
                value={settings.timeoutMs}
                onChange={(e) =>
                  updateSettings({ ...settings, timeoutMs: Number(e.target.value) })
                }
                className="w-full rounded-xl border px-3 py-2 outline-none"
                style={{
                  backgroundColor: "var(--bg-subtle)",
                  borderColor: "var(--border-strong)",
                  color: "var(--ink-primary)"
                }}
              >
                <option value={1500}>1,500 ms</option>
                <option value={3000}>3,000 ms (Default)</option>
                <option value={5000}>5,000 ms</option>
                <option value={8000}>8,000 ms</option>
              </select>
            </div>
          </div>

          <div className="grid grid-cols-2 gap-4">
            <div>
              <label className="mb-1.5 block font-medium">Shard Failure Policy</label>
              <select
                value={settings.partialPolicy}
                onChange={(e) =>
                  updateSettings({
                    ...settings,
                    partialPolicy: e.target.value as PartialFailurePolicy
                  })
                }
                className="w-full rounded-xl border px-3 py-2 outline-none"
                style={{
                  backgroundColor: "var(--bg-subtle)",
                  borderColor: "var(--border-strong)",
                  color: "var(--ink-primary)"
                }}
              >
                <option value="ALLOW_PARTIAL">Allow Partial Results</option>
                <option value="REQUIRE_ALL">Require All 3 Shards</option>
              </select>
            </div>

            <div>
              <label className="mb-1.5 block font-medium">Appearance Theme</label>
              <select
                value={settings.theme}
                onChange={(e) =>
                  updateSettings({ ...settings, theme: e.target.value as ThemePreference })
                }
                className="w-full rounded-xl border px-3 py-2 outline-none"
                style={{
                  backgroundColor: "var(--bg-subtle)",
                  borderColor: "var(--border-strong)",
                  color: "var(--ink-primary)"
                }}
              >
                <option value="system">System Default</option>
                <option value="light">Light Paper</option>
                <option value="dark">Dark Slate</option>
              </select>
            </div>
          </div>

          <label
            className="flex cursor-pointer items-start gap-3 rounded-xl border p-3.5"
            style={{
              backgroundColor: "var(--bg-subtle)",
              borderColor: "var(--border-hairline)"
            }}
          >
            <input
              type="checkbox"
              checked={settings.explain}
              onChange={(e) => updateSettings({ ...settings, explain: e.target.checked })}
              className="mt-1 h-4 w-4 accent-[var(--accent-primary)]"
            />
            <div>
              <span className="block font-medium">Enable Scoring Explanations</span>
              <span className="text-xs" style={{ color: "var(--ink-muted)" }}>
                Request structured BM25F, phrase, freshness, and authority signal breakdowns from shard nodes.
              </span>
            </div>
          </label>
        </div>

        <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t pt-4" style={{ borderColor: "var(--border-hairline)" }}>
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={resetSettings}
              className="inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium transition-colors hover:opacity-80"
              style={{ borderColor: "var(--border-strong)", color: "var(--ink-secondary)" }}
            >
              <RotateCcw className="h-3.5 w-3.5" />
              Reset defaults
            </button>
            <button
              type="button"
              onClick={() => clearRecentSearches()}
              className="inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium transition-colors hover:opacity-80"
              style={{ borderColor: "var(--border-strong)", color: "var(--ink-secondary)" }}
            >
              <Trash2 className="h-3.5 w-3.5" />
              Clear local history
            </button>
          </div>
          <button
            type="button"
            onClick={() => setSettingsOpen(false)}
            className="rounded-xl px-4 py-2 text-xs font-semibold text-white"
            style={{ backgroundColor: "var(--accent-primary)" }}
          >
            Done
          </button>
        </div>
      </div>
    </div>
  );
}
