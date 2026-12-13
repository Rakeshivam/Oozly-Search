"use client";

import React, { useCallback, useEffect, useId, useRef, useState } from "react";
import { Clock, Search, Sparkles, X } from "lucide-react";
import { fetchSuggestions, loadRecentSearches } from "@/lib/api-client";
import type { SuggestItem } from "@/lib/types";

interface SearchBoxProps {
  initialValue?: string;
  placeholder?: string;
  size?: "hero" | "compact";
  autoFocus?: boolean;
  onSubmitQuery: (query: string) => void;
}

interface DropdownOption {
  text: string;
  kind: "suggestion" | "recent";
  source?: string;
  frequency?: number;
}

export function SearchBox({
  initialValue = "",
  placeholder = "Search anything on Oozly — people, topics, news, docs, or code",
  size = "hero",
  autoFocus = false,
  onSubmitQuery
}: SearchBoxProps) {
  const [value, setValue] = useState(initialValue);
  const [open, setOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(-1);
  const [options, setOptions] = useState<DropdownOption[]>([]);
  const [suggestLoading, setSuggestLoading] = useState(false);

  const inputRef = useRef<HTMLInputElement>(null);
  const containerRef = useRef<HTMLDivElement>(null);
  const abortRef = useRef<AbortController | null>(null);
  const listboxId = useId();

  useEffect(() => {
    setValue(initialValue);
  }, [initialValue]);

  // Global `/` shortcut to focus search input when not already typing inside a control
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== "/" || event.ctrlKey || event.metaKey || event.altKey) {
        return;
      }
      const target = event.target as HTMLElement | null;
      const tag = target?.tagName?.toLowerCase();
      if (tag === "input" || tag === "textarea" || tag === "select" || target?.isContentEditable) {
        return;
      }
      event.preventDefault();
      inputRef.current?.focus();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, []);

  // Close dropdown on outside click
  useEffect(() => {
    const onPointerDown = (event: MouseEvent) => {
      if (!containerRef.current?.contains(event.target as Node)) {
        setOpen(false);
        setActiveIndex(-1);
      }
    };
    document.addEventListener("mousedown", onPointerDown);
    return () => document.removeEventListener("mousedown", onPointerDown);
  }, []);

  const populateRecentMatches = useCallback((query: string) => {
    const recent = loadRecentSearches();
    const clean = query.trim().toLowerCase();
    const filtered = clean
      ? recent.filter((item) => item.toLowerCase().includes(clean))
      : recent;
    return filtered.slice(0, 5).map<DropdownOption>((text) => ({ text, kind: "recent" }));
  }, []);

  useEffect(() => {
    if (!open) {
      return;
    }
    const clean = value.trim();
    const localRecent = populateRecentMatches(clean);

    if (clean.length < 2) {
      setOptions(localRecent);
      setActiveIndex(-1);
      return;
    }

    const handle = window.setTimeout(async () => {
      abortRef.current?.abort();
      const ctrl = new AbortController();
      abortRef.current = ctrl;
      setSuggestLoading(true);
      try {
        const res = await fetchSuggestions(clean, 6, ctrl.signal);
        const merged: DropdownOption[] = [];
        const seen = new Set<string>();

        res.suggestions.forEach((item: SuggestItem) => {
          const key = item.suggestion.toLowerCase();
          if (!seen.has(key)) {
            seen.add(key);
            merged.push({
              text: item.suggestion,
              kind: "suggestion",
              source: item.source,
              frequency: item.frequency
            });
          }
        });
        for (const rec of localRecent) {
          const key = rec.text.toLowerCase();
          if (!seen.has(key)) {
            seen.add(key);
            merged.push(rec);
          }
        }
        setOptions(merged.slice(0, 7));
        setActiveIndex(-1);
      } catch {
        setOptions(localRecent);
      } finally {
        setSuggestLoading(false);
      }
    }, 150);

    return () => {
      window.clearTimeout(handle);
      abortRef.current?.abort();
    };
  }, [value, open, populateRecentMatches]);

  const commitQuery = (raw: string) => {
    const trimmed = raw.trim();
    if (!trimmed) {
      inputRef.current?.focus();
      return;
    }
    setOpen(false);
    setActiveIndex(-1);
    onSubmitQuery(trimmed);
  };

  const handleKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.key === "ArrowDown") {
      event.preventDefault();
      if (!open) {
        setOpen(true);
        setOptions(populateRecentMatches(value));
        return;
      }
      if (options.length > 0) {
        setActiveIndex((prev) => (prev + 1) % options.length);
      }
    } else if (event.key === "ArrowUp") {
      event.preventDefault();
      if (open && options.length > 0) {
        setActiveIndex((prev) => (prev <= 0 ? options.length - 1 : prev - 1));
      }
    } else if (event.key === "Escape") {
      setOpen(false);
      setActiveIndex(-1);
    } else if (event.key === "Enter") {
      event.preventDefault();
      if (open && activeIndex >= 0 && options[activeIndex]) {
        const selected = options[activeIndex].text;
        setValue(selected);
        commitQuery(selected);
      } else {
        commitQuery(value);
      }
    }
  };

  const isHero = size === "hero";
  const trimmedQuery = value.trim();

  return (
    <div ref={containerRef} className="relative w-full">
      <form
        onSubmit={(e) => {
          e.preventDefault();
          commitQuery(value);
        }}
        role="search"
      >
        <div
          className={`flex items-center transition-all border border-solid ${
            isHero
              ? `h-[54px] gap-[12px] rounded-[27px] px-[16px] sm:px-[18px] bg-white ${
                  open
                    ? "border-[#81abf4] shadow-[0px_0px_0px_3px_rgba(26,115,232,0.12)]"
                    : "border-[#d1d5db] shadow-[0px_1px_3px_0px_rgba(15,23,42,0.04)] focus-within:border-[#81abf4] focus-within:shadow-[0px_0px_0px_3px_rgba(26,115,232,0.12)]"
                }`
              : `h-[42px] sm:h-[44px] gap-[8px] sm:gap-[12px] rounded-[28px] px-[11px] sm:px-[16px] ${
                  open
                    ? "bg-white border-[#81abf4] shadow-[0px_0px_0px_3px_rgba(26,115,232,0.12)]"
                    : "bg-[#f8fafc] border-[#e5e7eb] focus-within:bg-white focus-within:border-[#81abf4] focus-within:shadow-[0px_0px_0px_3px_rgba(26,115,232,0.12)]"
                }`
          }`}
        >
          <button
            type="submit"
            aria-label="Run search"
            className="relative shrink-0 cursor-pointer flex items-center justify-center"
          >
            {isHero ? (
              <div className="relative shrink-0 size-[22px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-search-blue.svg"
                />
              </div>
            ) : (
              <div className="relative shrink-0 size-[17px] sm:size-[20px] overflow-hidden">
                <div className="absolute inset-[16.67%]">
                  <div className="absolute inset-[-5.16%]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src="/search-assets/icon-results-search.svg"
                    />
                  </div>
                </div>
              </div>
            )}
          </button>

          <input
            ref={inputRef}
            id={`${listboxId}-input`}
            name="q"
            type="text"
            value={value}
            autoFocus={autoFocus}
            placeholder={placeholder}
            role="combobox"
            aria-expanded={open && options.length > 0}
            aria-controls={listboxId}
            aria-autocomplete="list"
            aria-activedescendant={
              activeIndex >= 0 ? `${listboxId}-opt-${activeIndex}` : undefined
            }
            onFocus={() => {
              setOpen(true);
              if (options.length === 0) {
                setOptions(populateRecentMatches(value));
              }
            }}
            onChange={(e) => {
              setValue(e.target.value);
              setOpen(true);
            }}
            onKeyDown={handleKeyDown}
            className={`min-w-0 flex-1 bg-transparent outline-none text-[#0f172a] placeholder:font-normal placeholder:text-[#667386] ${
              isHero
                ? "text-[16px] font-medium leading-[21px]"
                : "text-[14px] sm:text-[15px] font-medium leading-[19px] sm:leading-[20px]"
            }`}
          />

          {value.length > 0 && (
            <button
              type="button"
              aria-label="Clear search query"
              onClick={() => {
                setValue("");
                setActiveIndex(-1);
                inputRef.current?.focus();
              }}
              className="relative shrink-0 cursor-pointer flex items-center justify-center rounded-full hover:opacity-75 transition-opacity"
            >
              {isHero ? (
                <div className="relative shrink-0 size-[18px]">
                  <img
                    alt=""
                    className="block max-w-none size-full"
                    src="/search-assets/icon-close.svg"
                  />
                </div>
              ) : (
                <div className="relative shrink-0 size-[15px] sm:size-[17px] overflow-hidden">
                  <div className="absolute inset-1/4">
                    <div className="absolute inset-[-6.88%]">
                      <img
                        alt=""
                        className="block max-w-none size-full"
                        src="/search-assets/icon-results-close.svg"
                      />
                    </div>
                  </div>
                </div>
              )}
            </button>
          )}
        </div>
      </form>

      {open && (options.length > 0 || suggestLoading) && (
        <ul
          id={listboxId}
          role="listbox"
          className="absolute left-0 right-0 z-40 mt-[8px] flex flex-col overflow-hidden rounded-[18px] border border-[#e5e7eb] bg-white p-[7px] shadow-[0px_8px_24px_0px_rgba(15,23,42,0.08)]"
        >
          <li
            role="presentation"
            className="flex items-center px-[11px] py-[6px] text-[10px] font-semibold leading-[13px] tracking-[1.1px] text-[#536176] uppercase select-none"
          >
            Suggestions
          </li>

          {options.map((opt, idx) => {
            const active = idx === activeIndex;
            const iconSrc =
              opt.kind === "recent"
                ? "/search-assets/icon-clock.svg"
                : active
                  ? "/search-assets/icon-suggest-search-active.svg"
                  : "/search-assets/icon-suggest-search.svg";
            const arrowSrc = active
              ? "/search-assets/icon-suggest-arrow-active.svg"
              : "/search-assets/icon-suggest-arrow.svg";

            const lowerOpt = opt.text.toLowerCase();
            const lowerQuery = trimmedQuery.toLowerCase();
            const hasPrefixMatch =
              !active &&
              opt.kind === "suggestion" &&
              lowerQuery.length > 0 &&
              lowerOpt.startsWith(lowerQuery);

            return (
              <li
                key={`${opt.kind}-${opt.text}`}
                id={`${listboxId}-opt-${idx}`}
                role="option"
                aria-selected={active}
                onMouseEnter={() => setActiveIndex(idx)}
                onMouseDown={(e) => {
                  e.preventDefault();
                  setValue(opt.text);
                  commitQuery(opt.text);
                }}
                className={`flex w-full cursor-pointer items-center gap-[10px] rounded-[9px] px-[10px] py-[9px] text-left transition-colors ${
                  active ? "bg-[#edf4ff]" : "bg-white hover:bg-[#f8fafc]"
                }`}
              >
                <div className="relative shrink-0 size-[17px]">
                  <img alt="" className="block max-w-none size-full" src={iconSrc} />
                </div>

                <span
                  className={`min-w-0 flex-1 truncate text-[13px] leading-[17px] text-[#0f172a] ${
                    active ? "font-semibold" : "font-normal"
                  }`}
                >
                  {hasPrefixMatch ? (
                    <>
                      <span className="font-semibold">
                        {opt.text.slice(0, trimmedQuery.length)}
                      </span>
                      <span>{opt.text.slice(trimmedQuery.length)}</span>
                    </>
                  ) : (
                    opt.text
                  )}
                </span>

                <div className="relative shrink-0 size-[15px]">
                  <img alt="" className="block max-w-none size-full" src={arrowSrc} />
                </div>
              </li>
            );
          })}

          {suggestLoading && options.length === 0 && (
            <li className="px-[11px] py-[8px] text-[12px] text-[#536176]">
              Looking up query suggestions…
            </li>
          )}

          <li
            role="presentation"
            className="mt-[2px] flex items-center gap-[7px] border-t border-[#e5e7eb] px-[11px] pb-[3px] pt-[8px] select-none"
          >
            <kbd className="rounded-[4px] border border-[#e5e7eb] bg-[#f8fafc] px-[5px] py-[2px] text-[10px] font-medium leading-[13px] text-[#536176]">
              ↑
            </kbd>
            <kbd className="rounded-[4px] border border-[#e5e7eb] bg-[#f8fafc] px-[5px] py-[2px] text-[10px] font-medium leading-[13px] text-[#536176]">
              ↓
            </kbd>
            <span className="text-[11px] font-normal leading-[15px] text-[#536176]">to move</span>
            <kbd className="rounded-[4px] border border-[#e5e7eb] bg-[#f8fafc] px-[5px] py-[2px] text-[10px] font-medium leading-[13px] text-[#536176]">
              ↵
            </kbd>
            <span className="text-[11px] font-normal leading-[15px] text-[#536176]">to search</span>
          </li>
        </ul>
      )}
    </div>
  );
}
