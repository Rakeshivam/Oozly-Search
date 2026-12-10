"use client";

import React, { createContext, useCallback, useContext, useEffect, useState } from "react";
import { DEFAULT_SEARCH_SETTINGS, type SearchSettings } from "@/lib/types";
import { loadSearchSettings, saveSearchSettings } from "@/lib/api-client";

interface SearchSettingsContextValue {
  settings: SearchSettings;
  updateSettings: (next: SearchSettings) => void;
  resetSettings: () => void;
  settingsOpen: boolean;
  setSettingsOpen: (open: boolean) => void;
}

const SearchSettingsContext = createContext<SearchSettingsContextValue | null>(null);

function applyDocumentTheme(theme: SearchSettings["theme"]): void {
  if (typeof document === "undefined") {
    return;
  }
  if (theme === "system") {
    const prefersDark =
      typeof window !== "undefined" &&
      window.matchMedia &&
      window.matchMedia("(prefers-color-scheme: dark)").matches;
    document.documentElement.dataset.theme = prefersDark ? "dark" : "light";
  } else {
    document.documentElement.dataset.theme = theme;
  }
}

export function SearchSettingsProvider({ children }: { children: React.ReactNode }) {
  const [settings, setSettings] = useState<SearchSettings>(DEFAULT_SEARCH_SETTINGS);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [hydrated, setHydrated] = useState(false);

  useEffect(() => {
    const loaded = loadSearchSettings();
    setSettings(loaded);
    applyDocumentTheme(loaded.theme);
    setHydrated(true);
  }, []);

  useEffect(() => {
    if (!hydrated || settings.theme !== "system" || !window.matchMedia) {
      return;
    }
    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const listener = () => applyDocumentTheme("system");
    mq.addEventListener("change", listener);
    return () => mq.removeEventListener("change", listener);
  }, [hydrated, settings.theme]);

  const updateSettings = useCallback((next: SearchSettings) => {
    setSettings(next);
    saveSearchSettings(next);
    applyDocumentTheme(next.theme);
  }, []);

  const resetSettings = useCallback(() => {
    setSettings(DEFAULT_SEARCH_SETTINGS);
    saveSearchSettings(DEFAULT_SEARCH_SETTINGS);
    applyDocumentTheme(DEFAULT_SEARCH_SETTINGS.theme);
  }, []);

  return (
    <SearchSettingsContext.Provider
      value={{
        settings,
        updateSettings,
        resetSettings,
        settingsOpen,
        setSettingsOpen
      }}
    >
      {children}
    </SearchSettingsContext.Provider>
  );
}

export function useSearchSettings(): SearchSettingsContextValue {
  const ctx = useContext(SearchSettingsContext);
  if (!ctx) {
    throw new Error("useSearchSettings must be used inside SearchSettingsProvider");
  }
  return ctx;
}
