"use client";

import React from "react";
import { useRouter } from "next/navigation";
import { Cpu, Database, ShieldCheck, SlidersHorizontal, Sparkles } from "lucide-react";
import { OozlyLogo } from "@/components/OozlyLogo";
import { SearchBox } from "@/components/SearchBox";
import { SearchSettingsModal } from "@/components/SearchSettingsModal";
import { useSearchSettings } from "@/components/SearchSettingsContext";

const SAMPLE_QUERIES = [
  "distributed inverted index",
  "bm25f field ranking",
  "immutable index segments",
  "kafka outbox pattern"
];

export default function LandingPage() {
  const router = useRouter();
  const { settings, setSettingsOpen } = useSearchSettings();

  const navigateToSearch = (query: string) => {
    const qs = new URLSearchParams({ q: query });
    router.push(`/search?${qs.toString()}`);
  };

  return (
    <div className="min-h-screen flex flex-col justify-between">
      <header className="w-full px-5 py-4 sm:px-8 flex items-center justify-between">
        <div className="flex items-center gap-2 text-xs font-medium" style={{ color: "var(--ink-muted)" }}>
          <span
            className="inline-block h-2 w-2 rounded-full"
            style={{ backgroundColor: "var(--domain-ink)" }}
          />
          <span>Engine Profile: {settings.profile}</span>
        </div>

        <button
          type="button"
          onClick={() => setSettingsOpen(true)}
          className="inline-flex items-center gap-2 rounded-xl border px-3.5 py-2 text-xs font-medium transition-colors hover:opacity-85"
          style={{
            backgroundColor: "var(--bg-surface)",
            borderColor: "var(--border-hairline)",
            color: "var(--ink-secondary)"
          }}
        >
          <SlidersHorizontal className="h-3.5 w-3.5" />
          Search Settings
        </button>
      </header>

      <main className="mx-auto w-full max-w-3xl px-5 py-10 sm:py-16 flex flex-col items-center">
        <div className="mb-8 text-center">
          <div className="mb-3 flex justify-center">
            <OozlyLogo size="lg" />
          </div>
          <p className="text-sm sm:text-base max-w-xl mx-auto" style={{ color: "var(--ink-secondary)" }}>
            Independent web search built from first principles — custom segmented inverted index,
            global BM25F scoring, and transparent result explanations.
          </p>
        </div>

        <div className="w-full">
          <SearchBox size="hero" autoFocus onSubmitQuery={navigateToSearch} />
        </div>

        <div className="mt-5 flex flex-wrap items-center justify-center gap-2">
          <span className="text-xs mr-1" style={{ color: "var(--ink-muted)" }}>
            Try:
          </span>
          {SAMPLE_QUERIES.map((sample) => (
            <button
              key={sample}
              type="button"
              onClick={() => navigateToSearch(sample)}
              className="rounded-xl border px-3 py-1.5 text-xs font-medium transition-colors hover:opacity-85"
              style={{
                backgroundColor: "var(--bg-surface)",
                borderColor: "var(--border-hairline)",
                color: "var(--ink-secondary)"
              }}
            >
              {sample}
            </button>
          ))}
        </div>

        <div className="mt-12 grid w-full grid-cols-1 gap-3 sm:grid-cols-3">
          <div
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
          >
            <Database className="mb-2 h-4 w-4" style={{ color: "var(--accent-primary)" }} />
            <h2 className="text-xs font-semibold">Custom Segment Index</h2>
            <p className="mt-1 text-xs leading-relaxed" style={{ color: "var(--ink-muted)" }}>
              Variable-byte delta postings across 3 sharded MinIO-backed index partitions.
            </p>
          </div>
          <div
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
          >
            <Cpu className="mb-2 h-4 w-4" style={{ color: "var(--domain-ink)" }} />
            <h2 className="text-xs font-semibold">Explainable BM25F</h2>
            <p className="mt-1 text-xs leading-relaxed" style={{ color: "var(--ink-muted)" }}>
              Global IDF statistics combined with title, heading, phrase proximity, and freshness signals.
            </p>
          </div>
          <div
            className="rounded-2xl border p-4"
            style={{ backgroundColor: "var(--bg-surface)", borderColor: "var(--border-hairline)" }}
          >
            <ShieldCheck className="mb-2 h-4 w-4" style={{ color: "var(--accent-primary)" }} />
            <h2 className="text-xs font-semibold">SSRF-Hardened Crawler</h2>
            <p className="mt-1 text-xs leading-relaxed" style={{ color: "var(--ink-muted)" }}>
              Strict IP/DNS rebinding protection, robots.txt compliance, and zero ad-tech trackers.
            </p>
          </div>
        </div>
      </main>

      <footer
        className="w-full border-t px-5 py-4 text-center text-xs"
        style={{ borderColor: "var(--border-hairline)", color: "var(--ink-muted)" }}
      >
        <span className="inline-flex items-center gap-1.5">
          <Sparkles className="h-3.5 w-3.5" style={{ color: "var(--accent-primary)" }} />
          Press <kbd className="rounded border px-1.5 py-0.5 font-mono-code text-[10px]">/</kbd> anytime
          to focus search · Powered by Oozly Search Engine
        </span>
      </footer>

      <SearchSettingsModal />
    </div>
  );
}
