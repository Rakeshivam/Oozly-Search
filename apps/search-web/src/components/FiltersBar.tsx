"use client";

import React, { useState } from "react";
import { Calendar, Globe, RotateCcw, X } from "lucide-react";
import type { DatePreset } from "@/lib/types";

interface FiltersBarProps {
  domain: string;
  datePreset: DatePreset;
  customDateFrom: string;
  customDateTo: string;
  suggestedDomains: string[];
  onApplyDomain: (domain: string) => void;
  onSelectDatePreset: (preset: DatePreset, customFrom?: string, customTo?: string) => void;
  onClearAll: () => void;
}

const DATE_PRESETS: Array<{ value: DatePreset; label: string }> = [
  { value: "any", label: "Any time" },
  { value: "24h", label: "Past 24h" },
  { value: "7d", label: "Past 7 days" },
  { value: "30d", label: "Past 30 days" },
  { value: "1y", label: "Past year" },
  { value: "custom", label: "Custom range" }
];

export function FiltersBar({
  domain,
  datePreset,
  customDateFrom,
  customDateTo,
  suggestedDomains,
  onApplyDomain,
  onSelectDatePreset,
  onClearAll
}: FiltersBarProps) {
  const [domainDraft, setDomainDraft] = useState(domain);
  const [fromDraft, setFromDraft] = useState(customDateFrom);
  const [toDraft, setToDraft] = useState(customDateTo);

  const hasActiveFilter = Boolean(domain.trim()) || datePreset !== "any";

  return (
    <section
      aria-label="Search result filters"
      className="rounded-2xl border p-3.5 sm:p-4"
      style={{
        backgroundColor: "var(--bg-surface)",
        borderColor: "var(--border-hairline)"
      }}
    >
      <div className="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
        {/* Domain filter */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            onApplyDomain(domainDraft.trim());
          }}
          className="flex flex-wrap items-center gap-2"
        >
          <span
            className="inline-flex items-center gap-1.5 text-xs font-medium"
            style={{ color: "var(--ink-secondary)" }}
          >
            <Globe className="h-3.5 w-3.5" />
            Domain:
          </span>
          <div className="relative flex items-center">
            <input
              type="text"
              value={domainDraft}
              onChange={(e) => setDomainDraft(e.target.value)}
              placeholder="e.g. docs.oozly.dev"
              className="w-44 sm:w-52 rounded-xl border px-3 py-1.5 text-xs outline-none"
              style={{
                backgroundColor: "var(--bg-subtle)",
                borderColor: "var(--border-strong)",
                color: "var(--ink-primary)"
              }}
            />
            {domainDraft && (
              <button
                type="button"
                aria-label="Clear domain filter"
                onClick={() => {
                  setDomainDraft("");
                  onApplyDomain("");
                }}
                className="ml-1 rounded p-1"
                style={{ color: "var(--ink-muted)" }}
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
          <button
            type="submit"
            className="rounded-xl border px-3 py-1.5 text-xs font-medium transition-colors"
            style={{
              backgroundColor: "var(--bg-subtle)",
              borderColor: "var(--border-strong)",
              color: "var(--ink-primary)"
            }}
          >
            Apply
          </button>

          {suggestedDomains.slice(0, 3).map((d) => (
            <button
              key={d}
              type="button"
              onClick={() => {
                setDomainDraft(d);
                onApplyDomain(d);
              }}
              className="hidden sm:inline-flex rounded-lg border px-2.5 py-1 text-[11px] transition-colors"
              style={{
                backgroundColor:
                  domain.toLowerCase() === d.toLowerCase()
                    ? "var(--accent-tint)"
                    : "var(--bg-canvas)",
                borderColor:
                  domain.toLowerCase() === d.toLowerCase()
                    ? "var(--accent-primary)"
                    : "var(--border-hairline)",
                color:
                  domain.toLowerCase() === d.toLowerCase()
                    ? "var(--accent-primary)"
                    : "var(--ink-secondary)"
              }}
            >
              {d}
            </button>
          ))}
        </form>

        {/* Date filter pills */}
        <div className="flex flex-wrap items-center gap-1.5">
          <span
            className="inline-flex items-center gap-1.5 mr-1 text-xs font-medium"
            style={{ color: "var(--ink-secondary)" }}
          >
            <Calendar className="h-3.5 w-3.5" />
            Published:
          </span>
          {DATE_PRESETS.map((preset) => {
            const active = datePreset === preset.value;
            return (
              <button
                key={preset.value}
                type="button"
                onClick={() => {
                  if (preset.value === "custom") {
                    onSelectDatePreset("custom", fromDraft, toDraft);
                  } else {
                    onSelectDatePreset(preset.value);
                  }
                }}
                className="rounded-xl border px-2.5 py-1 text-xs font-medium transition-colors"
                style={{
                  backgroundColor: active ? "var(--accent-tint)" : "var(--bg-subtle)",
                  borderColor: active ? "var(--accent-primary)" : "var(--border-hairline)",
                  color: active ? "var(--accent-primary)" : "var(--ink-secondary)"
                }}
              >
                {preset.label}
              </button>
            );
          })}

          {hasActiveFilter && (
            <button
              type="button"
              onClick={() => {
                setDomainDraft("");
                setFromDraft("");
                setToDraft("");
                onClearAll();
              }}
              className="ml-1 inline-flex items-center gap-1 rounded-xl px-2.5 py-1 text-xs font-medium"
              style={{ color: "var(--err-ink)" }}
            >
              <RotateCcw className="h-3 w-3" />
              Reset
            </button>
          )}
        </div>
      </div>

      {datePreset === "custom" && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            onSelectDatePreset("custom", fromDraft, toDraft);
          }}
          className="mt-3 flex flex-wrap items-center gap-2 border-t pt-3 text-xs"
          style={{ borderColor: "var(--border-hairline)" }}
        >
          <label className="flex items-center gap-1.5" style={{ color: "var(--ink-secondary)" }}>
            <span>From:</span>
            <input
              type="date"
              value={fromDraft}
              onChange={(e) => setFromDraft(e.target.value)}
              className="rounded-lg border px-2.5 py-1 outline-none"
              style={{
                backgroundColor: "var(--bg-subtle)",
                borderColor: "var(--border-strong)",
                color: "var(--ink-primary)"
              }}
            />
          </label>
          <label className="flex items-center gap-1.5" style={{ color: "var(--ink-secondary)" }}>
            <span>To:</span>
            <input
              type="date"
              value={toDraft}
              onChange={(e) => setToDraft(e.target.value)}
              className="rounded-lg border px-2.5 py-1 outline-none"
              style={{
                backgroundColor: "var(--bg-subtle)",
                borderColor: "var(--border-strong)",
                color: "var(--ink-primary)"
              }}
            />
          </label>
          <button
            type="submit"
            className="rounded-lg px-3 py-1 font-medium text-white"
            style={{ backgroundColor: "var(--accent-primary)" }}
          >
            Apply Dates
          </button>
        </form>
      )}
    </section>
  );
}
