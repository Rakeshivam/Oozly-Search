"use client";

import { useEffect, useState } from "react";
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
  { value: "24h", label: "24h" },
  { value: "7d", label: "7d" },
  { value: "30d", label: "30d" }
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
  const [domainOpen, setDomainOpen] = useState(false);
  const [customOpen, setCustomOpen] = useState(datePreset === "custom");
  const [fromDraft, setFromDraft] = useState(customDateFrom);
  const [toDraft, setToDraft] = useState(customDateTo);

  useEffect(() => {
    setDomainDraft(domain);
  }, [domain]);

  useEffect(() => {
    setFromDraft(customDateFrom);
    setToDraft(customDateTo);
  }, [customDateFrom, customDateTo]);

  useEffect(() => {
    if (datePreset === "custom") {
      setCustomOpen(true);
    }
  }, [datePreset]);

  const hasDomain = domain.trim().length > 0;
  const isCustomActive = datePreset === "custom";
  const hasActiveFilter = hasDomain || datePreset !== "any";

  return (
    <section aria-label="Search filters" className="w-full">
      <div className="flex items-center gap-[7px] overflow-x-auto py-[8px]">
        {/* Domain pill */}
        <button
          type="button"
          onClick={() => {
            setDomainOpen((prev) => !prev);
            setCustomOpen(false);
          }}
          className={`inline-flex h-[34px] shrink-0 cursor-pointer items-center gap-[6px] rounded-[30px] border px-[12px] text-[12px] font-medium leading-[16px] whitespace-nowrap transition-colors ${
            hasDomain || domainOpen
              ? "border-[#d9e8ff] bg-[#edf4ff] text-[#175fbe]"
              : "border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
          }`}
        >
          <div className="relative shrink-0 size-[15px] overflow-hidden" aria-hidden="true">
            <div className="absolute inset-[12.5%]">
              <div className="absolute inset-[-4.58%]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-domain-globe.svg"
                />
              </div>
            </div>
          </div>
          <span>{hasDomain ? `Domain: ${domain}` : "Domain"}</span>
        </button>

        {/* Vertical hairline divider */}
        <div className="h-[20px] w-px shrink-0 bg-[#e5e7eb]" aria-hidden="true" />

        {/* Standard date preset pills */}
        {DATE_PRESETS.map((preset) => {
          const active = datePreset === preset.value;
          return (
            <button
              key={preset.value}
              type="button"
              onClick={() => {
                setCustomOpen(false);
                onSelectDatePreset(preset.value);
              }}
              className={`inline-flex h-[34px] shrink-0 cursor-pointer items-center rounded-[30px] border px-[10px] sm:px-[12px] text-[12px] font-medium leading-[16px] whitespace-nowrap transition-colors ${
                active
                  ? "border-[#d9e8ff] bg-[#edf4ff] text-[#175fbe]"
                  : "border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
              }`}
            >
              {preset.label}
            </button>
          );
        })}

        {/* Custom range pill */}
        <button
          type="button"
          onClick={() => {
            setDomainOpen(false);
            setCustomOpen((prev) => !prev);
          }}
          className={`inline-flex h-[34px] shrink-0 cursor-pointer items-center gap-[6px] rounded-[30px] border px-[12px] text-[12px] font-medium leading-[16px] whitespace-nowrap transition-colors ${
            isCustomActive || customOpen
              ? "border-[#d9e8ff] bg-[#edf4ff] text-[#175fbe]"
              : "border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
          }`}
        >
          <div className="relative shrink-0 size-[15px] overflow-hidden" aria-hidden="true">
            <div className="absolute inset-[12.5%_16.67%_16.67%_16.67%]">
              <div className="absolute inset-[-4.85%_-5.16%]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-calendar.svg"
                />
              </div>
            </div>
          </div>
          <span>Custom range</span>
        </button>

        {hasActiveFilter && (
          <button
            type="button"
            onClick={() => {
              setDomainDraft("");
              setFromDraft("");
              setToDraft("");
              setDomainOpen(false);
              setCustomOpen(false);
              onClearAll();
            }}
            className="inline-flex h-[34px] shrink-0 cursor-pointer items-center rounded-[30px] px-[10px] text-[12px] font-medium text-[#536176] hover:text-[#0f172a] whitespace-nowrap"
          >
            Clear all
          </button>
        )}
      </div>

      {/* Expandable Domain filter drawer */}
      {domainOpen && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            onApplyDomain(domainDraft.trim());
            setDomainOpen(false);
          }}
          className="mb-2.5 flex flex-wrap items-center gap-2 rounded-[12px] border border-[#e5e7eb] bg-[#f8fafc] px-3 py-2.5 text-[12px]"
        >
          <label htmlFor="oozly-domain-filter" className="font-medium text-[#536176]">
            Site:
          </label>
          <input
            id="oozly-domain-filter"
            type="text"
            value={domainDraft}
            onChange={(e) => setDomainDraft(e.target.value)}
            placeholder="e.g. japan-guide.com"
            className="h-[32px] min-w-[180px] flex-1 rounded-[8px] border border-[#e5e7eb] bg-white px-2.5 text-[12px] text-[#0f172a] outline-none focus:border-[#81abf4]"
          />
          <button
            type="submit"
            className="h-[32px] cursor-pointer rounded-[18px] bg-[#1763cc] px-3.5 text-[12px] font-semibold text-white hover:bg-[#1556b3]"
          >
            Apply
          </button>
          {hasDomain && (
            <button
              type="button"
              onClick={() => {
                setDomainDraft("");
                onApplyDomain("");
                setDomainOpen(false);
              }}
              className="h-[32px] cursor-pointer rounded-[18px] border border-[#e5e7eb] bg-white px-3 text-[12px] font-medium text-[#536176] hover:bg-[#fafafa]"
            >
              Remove
            </button>
          )}
          {suggestedDomains.slice(0, 3).map((d) => (
            <button
              key={d}
              type="button"
              onClick={() => {
                setDomainDraft(d);
                onApplyDomain(d);
                setDomainOpen(false);
              }}
              className="hidden sm:inline-flex h-[28px] cursor-pointer items-center rounded-[20px] border border-[#e5e7eb] bg-white px-2.5 text-[11px] font-medium text-[#536176] hover:bg-[#edf4ff] hover:text-[#175fbe]"
            >
              {d}
            </button>
          ))}
        </form>
      )}

      {/* Expandable Custom Date Range drawer */}
      {customOpen && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            onSelectDatePreset("custom", fromDraft, toDraft);
            setCustomOpen(false);
          }}
          className="mb-2.5 flex flex-wrap items-center gap-2.5 rounded-[12px] border border-[#e5e7eb] bg-[#f8fafc] px-3 py-2.5 text-[12px]"
        >
          <label className="flex items-center gap-1.5 text-[#536176]">
            <span className="font-medium">From:</span>
            <input
              type="date"
              value={fromDraft}
              onChange={(e) => setFromDraft(e.target.value)}
              className="h-[32px] rounded-[8px] border border-[#e5e7eb] bg-white px-2.5 text-[12px] text-[#0f172a] outline-none focus:border-[#81abf4]"
            />
          </label>
          <label className="flex items-center gap-1.5 text-[#536176]">
            <span className="font-medium">To:</span>
            <input
              type="date"
              value={toDraft}
              onChange={(e) => setToDraft(e.target.value)}
              className="h-[32px] rounded-[8px] border border-[#e5e7eb] bg-white px-2.5 text-[12px] text-[#0f172a] outline-none focus:border-[#81abf4]"
            />
          </label>
          <button
            type="submit"
            className="h-[32px] cursor-pointer rounded-[18px] bg-[#1763cc] px-3.5 text-[12px] font-semibold text-white hover:bg-[#1556b3]"
          >
            Apply range
          </button>
        </form>
      )}
    </section>
  );
}
