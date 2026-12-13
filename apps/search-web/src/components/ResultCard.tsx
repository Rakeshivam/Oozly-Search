"use client";

import React, { useState } from "react";
import { Calendar, ChevronDown, ChevronUp, ExternalLink, Filter, Globe, Layers, Sparkles } from "lucide-react";
import { extractDisplayHost, sanitizeExternalHttpUrl, tokenizeHighlightSegments } from "@/lib/sanitize";
import type { CandidateHitDto } from "@/lib/types";

interface ResultCardProps {
  hit: CandidateHitDto;
  query: string;
  onFilterDomain?: (domain: string) => void;
}

function HighlightedText({ text, query }: { text: string; query: string }) {
  const segments = tokenizeHighlightSegments(text, query);

  return (
    <>
      {segments.map((seg, i) =>
        seg.highlighted ? (
          <mark key={i} className="oozly-mark">
            {seg.text}
          </mark>
        ) : (
          <React.Fragment key={i}>{seg.text}</React.Fragment>
        )
      )}
    </>
  );
}

export function ResultCard({ hit, query, onFilterDomain }: ResultCardProps) {
  const [explainOpen, setExplainOpen] = useState(false);

  const safeUrl = sanitizeExternalHttpUrl(hit.url);
  const host = extractDisplayHost(hit.url, hit.domain);
  const formattedDate = hit.publishedAt
    ? new Date(hit.publishedAt).toLocaleDateString(undefined, {
        year: "numeric",
        month: "short",
        day: "numeric"
      })
    : null;

  const explanationObj = hit.explanation;
  const hasExplanation = Boolean(explanationObj && typeof explanationObj === "object");

  const isLiveWeb = hit.shardId < 0 || hit.source === "LIVE_WEB";

  return (
    <article
      className="group rounded-2xl border p-4 sm:p-5 transition-colors"
      style={{
        backgroundColor: "var(--bg-surface)",
        borderColor: "var(--border-hairline)"
      }}
    >
      <div className="mb-1.5 flex flex-wrap items-center justify-between gap-2 text-xs">
        <div className="flex flex-wrap items-center gap-2 min-w-0">
          <span
            className="inline-flex h-5 w-5 items-center justify-center rounded-md border"
            style={{
              backgroundColor: "var(--bg-subtle)",
              borderColor: "var(--border-hairline)",
              color: "var(--domain-ink)"
            }}
          >
            <Globe className="h-3 w-3" />
          </span>
          <span className="truncate font-medium" style={{ color: "var(--domain-ink)" }}>
            {host}
          </span>
          {safeUrl ? (
            <span className="hidden sm:inline truncate max-w-[340px]" style={{ color: "var(--ink-muted)" }}>
              {safeUrl}
            </span>
          ) : (
            <span className="font-mono-code text-[11px]" style={{ color: "var(--ink-muted)" }}>
              doc:{hit.docId.slice(0, 12)}
            </span>
          )}
          {onFilterDomain && host !== "indexed-document" && (
            <button
              type="button"
              onClick={() => onFilterDomain(host)}
              title={`Filter results to ${host}`}
              className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] opacity-0 transition-opacity group-hover:opacity-100 focus:opacity-100"
              style={{ backgroundColor: "var(--bg-subtle)", color: "var(--ink-secondary)" }}
            >
              <Filter className="h-2.5 w-2.5" />
              site:
            </button>
          )}
        </div>

        <div className="flex items-center gap-2 text-[11px]" style={{ color: "var(--ink-muted)" }}>
          {formattedDate && (
            <span className="inline-flex items-center gap-1">
              <Calendar className="h-3 w-3" />
              {formattedDate}
            </span>
          )}
          {isLiveWeb ? (
            <span
              className="inline-flex items-center gap-1 rounded-md px-2 py-0.5 font-mono-code"
              style={{ backgroundColor: "var(--bg-subtle)", color: "var(--accent-primary)" }}
              title={`Discovered via ${hit.replicaId} and queued to Oozly Crawler`}
            >
              <Sparkles className="h-3 w-3" />
              Live Web
            </span>
          ) : (
            <span
              className="inline-flex items-center gap-1 rounded-md px-2 py-0.5 font-mono-code"
              style={{ backgroundColor: "var(--bg-subtle)" }}
              title={`Served by Shard ${hit.shardId}, Replica ${hit.replicaId}`}
            >
              <Layers className="h-3 w-3" />
              S{hit.shardId} · {hit.score.toFixed(3)}
            </span>
          )}
        </div>
      </div>

      <h3 className="text-base sm:text-lg font-semibold leading-snug">
        {safeUrl ? (
          <a
            href={safeUrl}
            target="_blank"
            rel="noopener noreferrer nofollow"
            className="inline-flex items-center gap-1.5 hover:underline"
            style={{ color: "var(--accent-primary)" }}
          >
            <span>
              <HighlightedText text={hit.title || "(Untitled Document)"} query={query} />
            </span>
            <ExternalLink className="h-3.5 w-3.5 shrink-0 opacity-60" />
          </a>
        ) : (
          <span style={{ color: "var(--accent-primary)" }}>
            <HighlightedText text={hit.title || "(Untitled Document)"} query={query} />
          </span>
        )}
      </h3>

      <p className="mt-1.5 text-sm leading-relaxed" style={{ color: "var(--ink-secondary)" }}>
        {hit.snippet ? (
          <HighlightedText text={hit.snippet} query={query} />
        ) : (
          <span style={{ color: "var(--ink-muted)" }}>No text snippet extracted for this document.</span>
        )}
      </p>

      {hasExplanation && (
        <div className="mt-3 pt-2.5 border-t" style={{ borderColor: "var(--border-hairline)" }}>
          <button
            type="button"
            onClick={() => setExplainOpen((v) => !v)}
            className="inline-flex items-center gap-1 text-xs font-medium transition-colors hover:opacity-80"
            style={{ color: "var(--ink-muted)" }}
          >
            {explainOpen ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
            {explainOpen ? "Hide scoring explanation" : "Inspect ranking signals"}
          </button>

          {explainOpen && (
            <div
              className="mt-2.5 rounded-xl border p-3 text-xs"
              style={{
                backgroundColor: "var(--bg-subtle)",
                borderColor: "var(--border-hairline)"
              }}
            >
              <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                <span className="font-semibold" style={{ color: "var(--ink-primary)" }}>
                  Score Breakdown · Replica {hit.replicaId}
                </span>
                <span className="font-mono-code" style={{ color: "var(--ink-muted)" }}>
                  total = {hit.score.toFixed(4)}
                </span>
              </div>
              {Array.isArray(explanationObj?.components) && explanationObj.components.length > 0 ? (
                <div className="space-y-1.5">
                  {explanationObj.components.map((comp, idx) => (
                    <div
                      key={`${comp.signal ?? comp.name ?? "signal"}-${idx}`}
                      className="flex flex-wrap items-center justify-between gap-2 rounded-lg px-2.5 py-1.5"
                      style={{ backgroundColor: "var(--bg-surface)" }}
                    >
                      <div>
                        <span className="font-medium">{comp.signal ?? comp.name ?? "Signal"}</span>
                        {comp.description && (
                          <span className="ml-2 text-[11px]" style={{ color: "var(--ink-muted)" }}>
                            {comp.description}
                          </span>
                        )}
                      </div>
                      <span className="font-mono-code text-[11px]" style={{ color: "var(--ink-secondary)" }}>
                        <strong>
                          +{Number(comp.weightedContribution ?? comp.score ?? 0).toFixed(4)}
                        </strong>
                      </span>
                    </div>
                  ))}
                </div>
              ) : (
                <pre
                  className="font-mono-code max-h-44 overflow-auto text-[11px] leading-relaxed"
                  style={{ color: "var(--ink-secondary)" }}
                >
                  {JSON.stringify(explanationObj, null, 2)}
                </pre>
              )}
            </div>
          )}
        </div>
      )}
    </article>
  );
}
