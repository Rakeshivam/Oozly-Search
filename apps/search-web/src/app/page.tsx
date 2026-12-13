"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { OozlyLogo } from "@/components/OozlyLogo";
import { SearchBox } from "@/components/SearchBox";
import { useSearchSettings } from "@/components/SearchSettingsContext";
import { SearchSettingsModal } from "@/components/SearchSettingsModal";
import { clearRecentSearches } from "@/lib/api-client";

const STUDIO_URL = process.env.NEXT_PUBLIC_STUDIO_URL || "http://localhost:3001";

const TOPIC_SHORTCUTS = [
  {
    label: "Travel",
    query: "best places to visit in japan",
    icon: "/search-assets/icon-topic-travel.svg"
  },
  {
    label: "Food",
    query: "authentic ramen recipe",
    icon: "/search-assets/icon-topic-food.svg"
  },
  {
    label: "Outdoors",
    query: "japan hiking trails",
    icon: "/search-assets/icon-topic-outdoors.svg"
  },
  {
    label: "Culture",
    query: "world museum exhibitions",
    icon: "/search-assets/icon-topic-culture.svg"
  }
];

export default function HomePage() {
  const router = useRouter();
  const { settings, setSettingsOpen } = useSearchSettings();
  const [appsOpen, setAppsOpen] = useState(false);
  const [sessionOpen, setSessionOpen] = useState(false);
  const [infoModal, setInfoModal] = useState<"about" | "privacy" | null>(null);
  const [cleared, setCleared] = useState(false);
  const appsRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const handleClickOutside = (event: MouseEvent) => {
      if (appsRef.current && !appsRef.current.contains(event.target as Node)) {
        setAppsOpen(false);
        setSessionOpen(false);
      }
    };
    document.addEventListener("mousedown", handleClickOutside);
    return () => document.removeEventListener("mousedown", handleClickOutside);
  }, []);

  const handleSearchSubmit = (q: string) => {
    router.push(`/search?q=${encodeURIComponent(q)}&page=1`);
  };

  return (
    <div className="flex min-h-screen flex-col justify-between bg-[#fafafa]">
      {/* Top Bar */}
      <header className="w-full">
        <nav
          aria-label="Oozly navigation"
          className="mx-auto flex h-[68px] sm:h-[76px] w-full max-w-[1440px] items-center justify-between px-[18px] sm:px-[44px]"
        >
          <Link href="/" className="shrink-0" aria-label="Oozly Home">
            <OozlyLogo size="nav" variant="brand" />
          </Link>

          <div ref={appsRef} className="relative flex items-center gap-[6px] sm:gap-[8px]">
            <button
              type="button"
              aria-label="Oozly apps"
              aria-expanded={appsOpen}
              onClick={() => {
                setSessionOpen(false);
                setAppsOpen((prev) => !prev);
              }}
              className="flex size-[38px] sm:size-[40px] cursor-pointer items-center justify-center rounded-full transition-colors hover:bg-[#edf4ff]"
            >
              <div className="relative size-[20px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-apps-grid.svg"
                />
              </div>
            </button>

            <button
              type="button"
              aria-label="Open Search Settings"
              onClick={() => {
                setAppsOpen(false);
                setSessionOpen(false);
                setSettingsOpen(true);
              }}
              className="flex size-[38px] sm:size-[40px] cursor-pointer items-center justify-center rounded-full transition-colors hover:bg-[#edf4ff]"
            >
              <div className="relative size-[20px]">
                <img
                  alt=""
                  className="block max-w-none size-full"
                  src="/search-assets/icon-gear.svg"
                />
              </div>
            </button>

            <button
              type="button"
              aria-label="Search session & active engine profile"
              aria-expanded={sessionOpen}
              onClick={() => {
                setAppsOpen(false);
                setSessionOpen((prev) => !prev);
              }}
              className="flex h-[32px] sm:h-[34px] cursor-pointer items-center gap-[6px] rounded-full border border-[#e5e7eb] bg-white px-[10px] text-[12px] font-medium text-[#0f172a] transition-colors hover:bg-[#f8fafc]"
            >
              <span className="flex size-[18px] items-center justify-center rounded-full bg-[#1763cc] text-[10px] font-bold text-white">
                O
              </span>
              <span className="hidden sm:inline text-[#354358]">Session</span>
            </button>

            {sessionOpen && (
              <div className="absolute right-0 top-[48px] z-50 w-[248px] rounded-[16px] border border-[#e5e7eb] bg-white p-3 shadow-[0px_8px_24px_0px_rgba(15,23,42,0.08)]">
                <p className="text-[10px] font-semibold tracking-[1px] text-[#536176] uppercase">
                  Active Search Engine
                </p>
                <div className="mt-2 space-y-1.5 text-[12px]">
                  <div className="flex items-center justify-between">
                    <span className="text-[#536176]">Ranking</span>
                    <span className="font-mono-code text-[11px] font-medium text-[#0f172a]">
                      {settings.profile}
                    </span>
                  </div>
                  <div className="flex items-center justify-between">
                    <span className="text-[#536176]">Shard policy</span>
                    <span className="font-mono-code text-[11px] font-medium text-[#0f172a]">
                      {settings.partialPolicy}
                    </span>
                  </div>
                </div>
                <div className="mt-3 flex items-center gap-2 border-t border-[#e5e7eb] pt-2.5">
                  <button
                    type="button"
                    onClick={() => {
                      setSessionOpen(false);
                      setSettingsOpen(true);
                    }}
                    className="flex-1 cursor-pointer rounded-[18px] border border-[#e5e7eb] bg-white py-1.5 text-[11px] font-semibold text-[#0f172a] hover:bg-[#f8fafc]"
                  >
                    Configure
                  </button>
                  <a
                    href={STUDIO_URL}
                    className="flex-1 rounded-[18px] bg-[#edf4ff] py-1.5 text-center text-[11px] font-semibold text-[#175fbe] hover:bg-[#d9e8ff]"
                  >
                    Studio ↗
                  </a>
                </div>
              </div>
            )}

            {appsOpen && (
              <div className="absolute right-0 top-[48px] z-50 w-[236px] rounded-[16px] border border-[#e5e7eb] bg-white p-2 shadow-[0px_8px_24px_0px_rgba(15,23,42,0.08)]">
                <p className="px-2.5 py-1.5 text-[10px] font-semibold tracking-[1px] text-[#536176] uppercase">
                  Oozly Products
                </p>
                <Link
                  href="/"
                  onClick={() => setAppsOpen(false)}
                  className="flex items-center justify-between rounded-[10px] bg-[#edf4ff] px-2.5 py-2 text-[13px] font-semibold text-[#175fbe]"
                >
                  <span>Oozly Search</span>
                  <span className="text-[11px] font-medium">Active</span>
                </Link>
                <a
                  href={STUDIO_URL}
                  onClick={() => setAppsOpen(false)}
                  className="mt-1 flex items-center justify-between rounded-[10px] px-2.5 py-2 text-[13px] font-medium text-[#0f172a] hover:bg-[#f8fafc]"
                >
                  <span>Oozly Studio</span>
                  <span className="text-[11px] text-[#536176]">Console ↗</span>
                </a>
              </div>
            )}
          </div>
        </nav>
      </header>

      {/* Main Centered Hero Search Area */}
      <main className="flex flex-1 flex-col items-center px-[18px] pt-[54px] sm:pt-[118px] pb-[64px]">
        <div className="flex w-full max-w-[640px] flex-col items-center">
          <div className="flex flex-col items-center gap-[9px] sm:gap-[12px]">
            <OozlyLogo size="lg" variant="search" />
            <p className="text-center text-[14px] sm:text-[15px] font-normal leading-[18px] sm:leading-[20px] text-[#536176]">
              A clearer way to search the web.
            </p>
          </div>

          <div className="mt-[29px] sm:mt-[31px] w-full">
            <SearchBox size="hero" autoFocus onSubmitQuery={handleSearchSubmit} />
          </div>

          {/* Topic shortcuts */}
          <div className="mt-[25px] sm:mt-[27px] flex flex-col items-center gap-[10px]">
            <p className="text-[12px] font-medium leading-[16px] text-[#536176]">
              Explore a topic
            </p>
            <div className="flex flex-wrap items-center justify-center gap-[8px]">
              {TOPIC_SHORTCUTS.map((topic) => (
                <button
                  key={topic.label}
                  type="button"
                  onClick={() => handleSearchSubmit(topic.query)}
                  className="flex cursor-pointer items-center gap-[4px] sm:gap-[7px] rounded-[30px] border border-[#e5e7eb] bg-white px-[9px] sm:px-[13px] py-[8px] text-[11px] sm:text-[12px] font-medium leading-[15px] sm:leading-[16px] text-[#0f172a] transition-colors hover:border-[#d1d5db] hover:bg-[#f8fafc]"
                >
                  <div className="relative shrink-0 size-[14px] sm:size-[15px]">
                    <img
                      alt=""
                      className="block max-w-none size-full"
                      src={topic.icon}
                    />
                  </div>
                  <span>{topic.label}</span>
                </button>
              ))}
            </div>
          </div>
        </div>
      </main>

      {/* Bottom Footer */}
      <footer className="h-[60px] w-full shrink-0 border-t border-[#e5e7eb] bg-white">
        <div className="mx-auto flex h-full w-full max-w-[1440px] items-center justify-center sm:justify-between px-[18px] sm:px-[44px] text-[12px] leading-[16px] text-[#536176]">
          <div className="flex items-center gap-[24px] sm:gap-[25px] font-medium">
            <button
              type="button"
              onClick={() => setInfoModal("about")}
              className="cursor-pointer hover:text-[#0f172a]"
            >
              About Oozly
            </button>
            <button
              type="button"
              onClick={() => {
                setCleared(false);
                setInfoModal("privacy");
              }}
              className="cursor-pointer hover:text-[#0f172a]"
            >
              Privacy
            </button>
            <a href={STUDIO_URL} className="hover:text-[#0f172a]">
              Studio
            </a>
          </div>
          <p className="hidden sm:block font-normal">© 2026 Oozly</p>
        </div>
      </footer>

      {infoModal && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-[#0f172a]/32 p-4"
          role="dialog"
          aria-modal="true"
          onClick={(e) => {
            if (e.target === e.currentTarget) {
              setInfoModal(null);
            }
          }}
        >
          <div className="w-full max-w-[440px] rounded-[20px] border border-[#e5e7eb] bg-white p-6 shadow-[0px_16px_48px_0px_rgba(15,23,42,0.22)]">
            <div className="flex items-center justify-between gap-4">
              <h2 className="text-[18px] font-bold text-[#0f172a]">
                {infoModal === "about" ? "About Oozly Search" : "Privacy on Oozly Search"}
              </h2>
              <button
                type="button"
                aria-label="Close"
                onClick={() => setInfoModal(null)}
                className="flex size-8 cursor-pointer items-center justify-center rounded-full hover:bg-[#f8fafc]"
              >
                <img
                  alt=""
                  className="size-[18px]"
                  src="/search-assets/icon-modal-close.svg"
                />
              </button>
            </div>
            <p className="mt-3 text-[13px] leading-[20px] text-[#354358]">
              {infoModal === "about"
                ? "Oozly Search is an independent web search engine built on custom immutable index segments, distributed shards, and transparent BM25F ranking signals—no black-box ad auction."
                : "Oozly Search runs without third-party behavioral tracking or ad pixels. Recent searches stay solely in your browser and can be cleared at any time."}
            </p>
            <div className="mt-5 flex items-center justify-end gap-2">
              {infoModal === "privacy" && (
                <button
                  type="button"
                  onClick={() => {
                    clearRecentSearches();
                    setCleared(true);
                  }}
                  className="h-[36px] cursor-pointer rounded-[20px] border border-[#e5e7eb] bg-white px-4 text-[12px] font-semibold text-[#0f172a] hover:bg-[#f8fafc]"
                >
                  {cleared ? "History cleared" : "Clear local history"}
                </button>
              )}
              <button
                type="button"
                onClick={() => setInfoModal(null)}
                className="h-[36px] cursor-pointer rounded-[20px] bg-[#1763cc] px-4 text-[12px] font-semibold text-white hover:bg-[#1556b3]"
              >
                Close
              </button>
            </div>
          </div>
        </div>
      )}

      <SearchSettingsModal />
    </div>
  );
}
