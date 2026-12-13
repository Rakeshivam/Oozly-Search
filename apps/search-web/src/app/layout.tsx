import type { Metadata } from "next";
import { Inter, JetBrains_Mono } from "next/font/google";
import "./globals.css";
import { SearchSettingsProvider } from "@/components/SearchSettingsContext";

const inter = Inter({
  subsets: ["latin"],
  variable: "--font-inter",
  display: "swap"
});

const jetbrainsMono = JetBrains_Mono({
  subsets: ["latin"],
  variable: "--font-jetbrains-mono",
  display: "swap"
});

export const metadata: Metadata = {
  title: "Oozly Search — A clearer way to search the web",
  description:
    "Independent web search engine powered by custom segment-based inverted indexes, global BM25F scoring, and transparent ranking signals."
};

export default function RootLayout({
  children
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html lang="en" className={`${inter.variable} ${jetbrainsMono.variable}`}>
      <body className="min-h-screen bg-[#fafafa] text-[#0f172a] font-sans antialiased selection:bg-[#d9e8ff] selection:text-[#0f172a]">
        <SearchSettingsProvider>{children}</SearchSettingsProvider>
      </body>
    </html>
  );
}
