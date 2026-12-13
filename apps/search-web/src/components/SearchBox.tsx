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
          className={`flex items-center gap-2 rounded-2xl border transition-all ${
            isHero ? "px-4 py-3 sm:px-5 sm:py-3.5" : "px-3.5 py-2"
          }`}
          style={{
            backgroundColor: "var(--bg-surface)",
            borderColor: open ? "var(--accent-primary)" : "var(--border-strong)",
            boxShadow: "var(--shadow-bar)"
          }}
        >
          <Search
            className={isHero ? "h-5 w-5 shrink-0" : "h-4 w-4 shrink-0"}
            style={{ color: "var(--ink-muted)" }}
          />
          <input
            ref={inputRef}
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
            className={`w-full bg-transparent outline-none ${
              isHero ? "text-base sm:text-lg" : "text-sm sm:text-base"
            }`}
            style={{ color: "var(--ink-primary)" }}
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
              className="rounded-lg p-1 transition-colors hover:opacity-80"
              style={{ color: "var(--ink-muted)" }}
            >
              <X className="h-4 w-4" />
            </button>
          )}
          <button
            type="submit"
            className={`shrink-0 rounded-xl font-medium text-white transition-colors ${
              isHero ? "px-4 py-2 text-sm" : "px-3.5 py-1.5 text-xs sm:text-sm"
            }`}
            style={{ backgroundColor: "var(--accent-primary)" }}
          >
            Search
          </button>
        </div>
      </form>

      {open && (options.length > 0 || suggestLoading) && (
        <ul
          id={listboxId}
          role="listbox"
          className="absolute left-0 right-0 z-40 mt-2 overflow-hidden rounded-2xl border py-1.5"
          style={{
            backgroundColor: "var(--bg-surface)",
            borderColor: "var(--border-hairline)",
            boxShadow: "var(--shadow-popover)"
          }}
        >
          {options.map((opt, idx) => {
            const active = idx === activeIndex;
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
                className="flex cursor-pointer items-center justify-between gap-3 px-4 py-2.5 text-sm transition-colors"
                style={{
                  backgroundColor: active ? "var(--bg-hover)" : "transparent",
                  color: "var(--ink-primary)"
                }}
              >
                <span className="flex items-center gap-2.5 truncate">
                  {opt.kind === "suggestion" ? (
                    <Sparkles className="h-4 w-4 shrink-0" style={{ color: "var(--accent-primary)" }} />
                  ) : (
                    <Clock className="h-4 w-4 shrink-0" style={{ color: "var(--ink-muted)" }} />
                  )}
                  <span className="truncate">{opt.text}</span>
                </span>
                <span className="text-xs shrink-0" style={{ color: "var(--ink-muted)" }}>
                  {opt.kind === "suggestion"
                    ? opt.source === "live_web"
                      ? "Web"
                      : opt.frequency
                        ? `${opt.frequency} queries`
                        : "Suggested"
                    : "Recent"}
                </span>
              </li>
            );
          })}
          {suggestLoading && options.length === 0 && (
            <li className="px-4 py-2 text-xs" style={{ color: "var(--ink-muted)" }}>
              Looking up query suggestions...
            </li>
          )}
        </ul>
      )}
    </div>
  );
}
