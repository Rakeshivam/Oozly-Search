"use client";

import { useState } from "react";
import {
  extractDisplayHost,
  sanitizeExternalHttpUrl,
  tokenizeHighlightSegments
} from "@/lib/sanitize";
import type { CandidateHitDto, SearchExplanationComponent } from "@/lib/types";

interface ResultCardProps {
  hit: CandidateHitDto;
  query: string;
  onFilterDomain?: (domain: string) => void;
}

const FAVICON_PALETTE = [
  "#1a73e8",
  "#0d7a5f",
  "#d97706",
  "#7c3aed",
  "#dc2626",
  "#0891b2",
  "#2563eb"
];

function getSitePaletteColor(host: string): string {
  let hash = 0;
  for (let i = 0; i < host.length; i += 1) {
    hash = (hash * 31 + host.charCodeAt(i)) >>> 0;
  }
  return FAVICON_PALETTE[hash % FAVICON_PALETTE.length];
}

const SUBDOMAIN_PREFIXES = new Set(["www", "en", "m", "mobile", "docs", "developer", "blog"]);

function formatSiteName(host: string): string {
  const clean = host.replace(/^www\./i, "");
  if (!clean || clean === "indexed-document") {
    return "Oozly Index";
  }
  const parts = clean.split(".").filter(Boolean);
  const candidate =
    parts.length >= 3 && SUBDOMAIN_PREFIXES.has(parts[0].toLowerCase())
      ? parts[1]
      : parts[0] || clean;
  return candidate
    .split(/[-_]/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(" ");
}

function formatBreadcrumb(safeUrl: string | null, displayHost: string): string {
  const cleanHost = displayHost.replace(/^www\./i, "");
  if (!safeUrl) {
    return cleanHost;
  }
  try {
    const parsed = new URL(safeUrl);
    const segments = parsed.pathname
      .split("/")
      .map((s) => s.trim())
      .filter(Boolean)
      .slice(0, 3);
    if (segments.length === 0) {
      return cleanHost;
    }
    return `${cleanHost} › ${segments.join(" › ")}`;
  } catch {
    return cleanHost;
  }
}

function formatDate(rawDate?: string | null): string | null {
  if (!rawDate) {
    return null;
  }
  const parsed = new Date(rawDate);
  if (Number.isNaN(parsed.getTime())) {
    return null;
  }
  return parsed.toLocaleDateString("en-US", {
    year: "numeric",
    month: "short",
    day: "numeric"
  });
}

function mapSignalMeta(rawName: string): {
  title: string;
  tag: string;
  description: string;
} {
  const lower = rawName.toLowerCase();
  if (lower.includes("bm25f") || lower.includes("bm25") || lower.includes("tf")) {
    return {
      title: "Keyword match",
      tag: lower.includes("bm25f") ? "BM25F" : lower.includes("tf") ? "TF-IDF" : "BM25",
      description: "Matches across the title and page."
    };
  }
  if (lower.includes("phrase") || lower.includes("prox")) {
    return {
      title: "Word order",
      tag: lower.includes("prox") ? "Proximity" : "Phrase",
      description: "Query words appear together."
    };
  }
  if (lower.includes("fresh") || lower.includes("recen")) {
    return {
      title: "How recent",
      tag: "Freshness",
      description: "Recently updated pages get a small boost."
    };
  }
  if (lower.includes("title") || lower.includes("head")) {
    return {
      title: "Title & headings",
      tag: "Structure",
      description: "Strong match inside page title or headings."
    };
  }
  if (lower.includes("auth") || lower.includes("rank") || lower.includes("link")) {
    return {
      title: "Site authority",
      tag: "Authority",
      description: "Incoming link and domain trust signal."
    };
  }
  return {
    title: rawName,
    tag: "Signal",
    description: "Ranking contribution for this document."
  };
}

function HighlightedText({ text, query }: { text: string; query: string }) {
  const segments = tokenizeHighlightSegments(text, query);
  return (
    <>
      {segments.map((seg, idx) =>
        seg.highlighted ? (
          <mark
            key={`${idx}-${seg.text}`}
            className="rounded-[3px] bg-[#fef3c7] px-[2px] font-medium text-[#0f172a]"
          >
            {seg.text}
          </mark>
        ) : (
          <span key={`${idx}-${seg.text}`}>{seg.text}</span>
        )
      )}
    </>
  );
}

interface RankSignalBar {
  title: string;
  tag: string;
  description: string;
  pct: number;
  contributionText?: string;
}

function buildSignalBars(hit: CandidateHitDto, hasDate: boolean): RankSignalBar[] {
  const components: SearchExplanationComponent[] = Array.isArray(hit.explanation?.components)
    ? hit.explanation.components
    : [];

  if (components.length > 0) {
    const scored = components.map((comp) => {
      const rawName = comp.signal || comp.name || "Signal";
      const val = Math.abs(comp.weightedContribution ?? comp.score ?? 0);
      return { comp, rawName, val };
    });
    const maxVal = Math.max(...scored.map((s) => s.val), 0.001);

    return scored.slice(0, 4).map(({ comp, rawName, val }) => {
      const meta = mapSignalMeta(rawName);
      const pct = Math.max(14, Math.min(96, Math.round((val / maxVal) * 92)));
      return {
        title: meta.title,
        tag: meta.tag,
        description: comp.description || meta.description,
        pct,
        contributionText:
          typeof comp.weightedContribution === "number"
            ? `+${comp.weightedContribution.toFixed(2)}`
            : typeof comp.score === "number"
              ? comp.score.toFixed(2)
              : undefined
      };
    });
  }

  if (hit.shardId < 0 || hit.source === "live_web") {
    const bars: RankSignalBar[] = [
      {
        title: "Live Web Discovery",
        tag: "External index",
        description: "Retrieved dynamically because local shard matches were below threshold.",
        pct: Math.max(36, Math.min(94, Math.round(hit.score * 90))),
        contributionText: hit.score.toFixed(2)
      },
      {
        title: "Query overlap",
        tag: "Title & snippet",
        description: "Matched against page title and summary text.",
        pct: Math.max(28, Math.min(82, Math.round(hit.score * 75)))
      }
    ];
    if (hasDate) {
      bars.push({
        title: "Published timestamp",
        tag: "Metadata",
        description: "Publication date extracted from source metadata.",
        pct: 48
      });
    }
    return bars;
  }

  return [
    {
      title: "Shard relevance",
      tag: hit.explanation?.profile ?? "BM25F",
      description: "Combined term frequency, field weight, and corpus IDF across indexed shards.",
      pct: Math.max(24, Math.min(94, Math.round(hit.score * 10))),
      contributionText: hit.score.toFixed(2)
    }
  ];
}

export function ResultCard({ hit, query, onFilterDomain }: ResultCardProps) {
  const [explainOpen, setExplainOpen] = useState(false);

  const safeUrl = sanitizeExternalHttpUrl(hit.url);
  const displayHost = extractDisplayHost(hit.url, hit.domain);
  const siteName = formatSiteName(displayHost);
  const breadcrumb = formatBreadcrumb(safeUrl, displayHost);
  const dateLabel = formatDate(hit.publishedAt);
  const faviconBg = getSitePaletteColor(displayHost);
  const faviconChar = (displayHost.replace(/^www\./i, "").charAt(0) || "O").toUpperCase();
  const signalBars = buildSignalBars(hit, Boolean(dateLabel));

  return (
    <article className="flex w-full flex-col gap-[8px] rounded-[14px] border border-[#e5e7eb] bg-white p-[14px] sm:px-[19px] sm:py-[17px]">
      {/* Site identity & breadcrumb */}
      <div className="flex w-full items-center gap-[9px]">
        <div
          className="flex size-[20px] shrink-0 items-center justify-center rounded-full text-[11px] font-bold text-white"
          style={{ backgroundColor: faviconBg }}
          aria-hidden="true"
        >
          {faviconChar}
        </div>
        <div className="min-w-0 flex-1">
          <div className="truncate text-[13px] font-semibold leading-[17px] text-[#0f172a]">
            {siteName}
          </div>
          {onFilterDomain && displayHost !== "indexed-document" ? (
            <button
              type="button"
              onClick={() => onFilterDomain(displayHost)}
              title={`Filter results to ${displayHost}`}
              className="block max-w-full cursor-pointer truncate text-left text-[11px] font-medium leading-[15px] text-[#0d7a5f] hover:underline"
            >
              {breadcrumb}
            </button>
          ) : (
            <div className="truncate text-[11px] font-medium leading-[15px] text-[#0d7a5f]">
              {breadcrumb}
            </div>
          )}
        </div>
      </div>

      {/* Title link */}
      {safeUrl ? (
        <a
          href={safeUrl}
          target="_blank"
          rel="noopener noreferrer"
          className="block w-full text-[17px] sm:text-[20px] font-semibold leading-[23px] sm:leading-[27px] text-[#1a73e8] hover:underline break-words"
        >
          {hit.title || safeUrl}
        </a>
      ) : (
        <div className="w-full text-[17px] sm:text-[20px] font-semibold leading-[23px] sm:leading-[27px] text-[#1a73e8] break-words">
          {hit.title || "Untitled Document"}
        </div>
      )}

      {/* Snippet with highlighted query terms */}
      {hit.snippet && (
        <p className="w-full text-[13px] sm:text-[14px] font-normal leading-[19px] text-[#354358] line-clamp-2 break-words">
          <HighlightedText text={hit.snippet} query={query} />
        </p>
      )}

      {/* Bottom metadata & Score details toggle */}
      <div className="flex w-full items-center justify-between pt-[1px]">
        <span className="text-[11px] font-normal leading-[15px] text-[#536176]">
          {dateLabel ||
            (hit.shardId < 0 || hit.source === "live_web"
              ? "Web result"
              : `Shard ${hit.shardId}`)}
        </span>

        <button
          type="button"
          onClick={() => setExplainOpen((prev) => !prev)}
          aria-expanded={explainOpen}
          className="inline-flex cursor-pointer items-center gap-[5px] rounded-[20px] border border-[#e5e7eb] bg-[#f8fafc] px-[8px] py-[4px] text-[11px] font-medium leading-[15px] text-[#536176] transition-colors hover:border-[#d9e8ff] hover:bg-[#edf4ff] hover:text-[#175fbe]"
        >
          <span>Score details</span>
          <div className="relative shrink-0 size-[13px] overflow-hidden" aria-hidden="true">
            <div className="absolute bottom-[37.5%] left-1/4 right-1/4 top-[37.5%]">
              <div className="absolute inset-[-13.75%_-6.88%]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src={
                    explainOpen
                      ? "/search-assets/icon-chevron-up.svg"
                      : "/search-assets/icon-chevron-down.svg"
                  }
                />
              </div>
            </div>
          </div>
        </button>
      </div>

      {/* Expandable Why this result ranks panel */}
      {explainOpen && (
        <div className="mt-[2px] flex w-full flex-col gap-[9px] rounded-[9px] border border-[#dfe9f8] bg-[#f7faff] px-[13px] py-[12px]">
          <div className="flex items-center justify-between">
            <p className="text-[13px] font-semibold leading-[18px] text-[#0f172a]">
              Why this result ranks
            </p>
            <span className="font-mono-code text-[11px] text-[#536176]">
              Score {hit.score.toFixed(2)}
            </span>
          </div>

          {signalBars.map((bar) => (
            <div key={`${bar.title}-${bar.tag}`} className="flex w-full flex-col gap-[2px]">
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-[5px] whitespace-nowrap">
                  <span className="text-[11px] font-semibold leading-[15px] text-[#0f172a]">
                    {bar.title}
                  </span>
                  <span className="text-[10px] font-medium leading-[14px] text-[#536176]">
                    · {bar.tag}
                  </span>
                </div>
                {bar.contributionText && (
                  <span className="font-mono-code text-[10px] text-[#536176]">
                    {bar.contributionText}
                  </span>
                )}
              </div>
              <div className="flex h-[4px] w-full items-center overflow-hidden rounded-[9px] bg-[#dfe9f8]">
                <div
                  className="h-[4px] rounded-[9px] bg-[#1a73e8]"
                  style={{ width: `${bar.pct}%` }}
                />
              </div>
              <p className="text-[10px] font-normal leading-[14px] text-[#536176]">
                {bar.description}
              </p>
            </div>
          ))}
        </div>
      )}
    </article>
  );
}
