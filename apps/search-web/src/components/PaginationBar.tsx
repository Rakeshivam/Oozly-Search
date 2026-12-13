"use client";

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
  onPageChange
}: PaginationBarProps) {
  const effectiveTotalPages = Math.max(1, totalPages);
  if (effectiveTotalPages <= 1) {
    return null;
  }

  const windowSize = 3;
  const start = Math.max(1, page - Math.floor(windowSize / 2));
  const end = Math.min(effectiveTotalPages, start + windowSize - 1);
  const adjustedStart = Math.max(1, end - windowSize + 1);

  const pages: number[] = [];
  for (let p = adjustedStart; p <= end; p += 1) {
    pages.push(p);
  }

  return (
    <nav
      aria-label="Search results pagination"
      className="flex w-full items-center justify-center gap-[6px] pt-[14px]"
    >
      <button
        type="button"
        disabled={page <= 1}
        onClick={() => onPageChange(page - 1)}
        className={`inline-flex h-[34px] items-center rounded-[30px] border px-[10px] text-[12px] font-medium leading-[16px] transition-colors ${
          page <= 1
            ? "cursor-default border-[#e5e7eb] bg-[#fafafa] text-[#667386]"
            : "cursor-pointer border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
        }`}
      >
        Prev
      </button>

      {adjustedStart > 1 && (
        <>
          <button
            type="button"
            onClick={() => onPageChange(1)}
            className="inline-flex h-[34px] cursor-pointer items-center rounded-[30px] border border-[#e5e7eb] bg-white px-[13px] text-[12px] font-medium leading-[16px] text-[#536176] hover:bg-[#f8fafc]"
          >
            1
          </button>
          {adjustedStart > 2 && (
            <span className="px-1 text-[12px] text-[#667386]">…</span>
          )}
        </>
      )}

      {pages.map((p) => {
        const current = p === page;
        return (
          <button
            key={p}
            type="button"
            aria-current={current ? "page" : undefined}
            onClick={() => onPageChange(p)}
            className={`inline-flex h-[34px] cursor-pointer items-center rounded-[30px] border px-[13px] text-[12px] font-medium leading-[16px] transition-colors ${
              current
                ? "border-[#d9e8ff] bg-[#edf4ff] text-[#175fbe]"
                : "border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
            }`}
          >
            {p}
          </button>
        );
      })}

      {end < effectiveTotalPages && (
        <>
          {end < effectiveTotalPages - 1 && (
            <span className="px-1 text-[12px] text-[#667386]">…</span>
          )}
          <button
            type="button"
            onClick={() => onPageChange(effectiveTotalPages)}
            className="inline-flex h-[34px] cursor-pointer items-center rounded-[30px] border border-[#e5e7eb] bg-white px-[13px] text-[12px] font-medium leading-[16px] text-[#536176] hover:bg-[#f8fafc]"
          >
            {effectiveTotalPages}
          </button>
        </>
      )}

      <button
        type="button"
        disabled={page >= effectiveTotalPages}
        onClick={() => onPageChange(page + 1)}
        className={`inline-flex h-[34px] items-center gap-[6px] rounded-[30px] border px-[10px] text-[12px] font-medium leading-[16px] transition-colors ${
          page >= effectiveTotalPages
            ? "cursor-default border-[#e5e7eb] bg-[#fafafa] text-[#667386]"
            : "cursor-pointer border-[#e5e7eb] bg-white text-[#536176] hover:bg-[#f8fafc]"
        }`}
      >
        <span>Next</span>
        <div className="relative shrink-0 size-[12px] overflow-hidden" aria-hidden="true">
          <div className="absolute bottom-1/4 left-[37.5%] right-[37.5%] top-1/4">
            <div className="absolute inset-[-6.87%_-13.75%]">
              <img
                alt=""
                className="block max-w-none size-full"
                src="/search-assets/icon-chevron-right.svg"
              />
            </div>
          </div>
        </div>
      </button>
    </nav>
  );
}
