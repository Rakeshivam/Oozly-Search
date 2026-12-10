import type { Metadata } from "next";
import type { ReactNode } from "react";
import "./globals.css";
import { SearchSettingsProvider } from "@/components/SearchSettingsContext";

export const metadata: Metadata = {
  title: "Oozly Search — Independent Distributed Web Search",
  description:
    "Fast, transparent web search powered by Oozly Search's custom inverted index, BM25F multi-field ranking, and distributed 3-shard retrieval."
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en" suppressHydrationWarning>
      <body>
        <SearchSettingsProvider>{children}</SearchSettingsProvider>
      </body>
    </html>
  );
}
