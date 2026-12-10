"use client";

import React from "react";
import { ChevronLeft, ChevronRight } from "lucide-react";

interface PaginationBarProps {
  page: number;
  totalPages: number;
  totalHits: number;
  pageSize: number;
  onPageChange: (nextPage: number) => void;
}

export function PaginationBar({
  page,
  totalPages,
  totalHits,
  pageSize,
  onPageChange
}: PaginationBarProps) {
  if (totalPages <= 1) {
    return null;
  }

  const effectiveTotalPages = Math.min(totalPages, 25);
  const windowPages: number[] = [];
  const start = Math.max(1, page - 2);
  const end = Math.min(effectiveTotalPages, page + 2);
  for (let p = start; p <= end; p++) {
    windowPages.push(p);
  }

  const startItem = (page - 1) * pageSize + 1;
  const endItem = Math.min(totalHits, page * pageSize);

  return (
    <nav
      aria-label="Search results pagination"
      className="flex flex-col sm:flex-row items-center justify-between gap-3 pt-4"
    >
      <p className="text-xs" style={{ color: "var(--ink-muted)" }}>
        Showing {startItem}–{endItem} of {totalHits.toLocaleString()} matches
      </p>

      <div className="flex items-center gap-1.5">
        <button
          type="button"
          disabled={page <= 1}
          onClick={() => onPageChange(page - 1)}
          className="inline-flex items-center gap-1 rounded-xl border px-3 py-1.5 text-xs font-medium disabled:opacity-40"
          style={{
            backgroundColor: "var(--bg-surface)",
            borderColor: "var(--border-strong)",
            color: "var(--ink-primary)"
          }}
        >
          <ChevronLeft className="h-3.5 w-3.5" />
          Prev
        </button>

        {start > 1 && (
          <>
            <button
              type="button"
              onClick={() => onPageChange(1)}
              className="rounded-xl border px-3 py-1.5 text-xs font-medium"
              style={{
                backgroundColor: "var(--bg-surface)",
                borderColor: "var(--border-hairline)",
                color: "var(--ink-secondary)"
              }}
            >
              1
            </button>
            {start > 2 && (
              <span className="px-1 text-xs" style={{ color: "var(--ink-muted)" }}>
                …
              </span>
            )}
          </>
        )}

        {windowPages.map((p) => (
          <button
            key={p}
            type="button"
            onClick={() => onPageChange(p)}
            aria-current={p === page ? "page" : undefined}
            className="rounded-xl border px-3 py-1.5 text-xs font-semibold transition-colors"
            style={{
              backgroundColor: p === page ? "var(--accent-primary)" : "var(--bg-surface)",
              borderColor: p === page ? "var(--accent-primary)" : "var(--border-hairline)",
              color: p === page ? "#ffffff" : "var(--ink-secondary)"
            }}
          >
            {p}
          </button>
        ))}

        {end < effectiveTotalPages && (
          <>
            {end < effectiveTotalPages - 1 && (
              <span className="px-1 text-xs" style={{ color: "var(--ink-muted)" }}>
                …
              </span>
            )}
            <button
              type="button"
              onClick={() => onPageChange(effectiveTotalPages)}
              className="rounded-xl border px-3 py-1.5 text-xs font-medium"
              style={{
                backgroundColor: "var(--bg-surface)",
                borderColor: "var(--border-hairline)",
                color: "var(--ink-secondary)"
              }}
            >
              {effectiveTotalPages}
            </button>
          </>
        )}

        <button
          type="button"
          disabled={page >= effectiveTotalPages}
          onClick={() => onPageChange(page + 1)}
          className="inline-flex items-center gap-1 rounded-xl border px-3 py-1.5 text-xs font-medium disabled:opacity-40"
          style={{
            backgroundColor: "var(--bg-surface)",
            borderColor: "var(--border-strong)",
            color: "var(--ink-primary)"
          }}
        >
          Next
          <ChevronRight className="h-3.5 w-3.5" />
        </button>
      </div>
    </nav>
  );
}
