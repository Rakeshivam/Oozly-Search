import type { Metadata } from "next";
import type { ReactNode } from "react";
import { Inter, Roboto_Mono } from "next/font/google";
import "./globals.css";

const inter = Inter({
  subsets: ["latin"],
  weight: ["400", "500", "600"],
  variable: "--font-inter"
});

const robotoMono = Roboto_Mono({
  subsets: ["latin"],
  weight: ["400", "600"],
  variable: "--font-roboto-mono"
});

export const metadata: Metadata = {
  title: "Oozly Studio — Distributed Search Control Plane",
  description:
    "Operational observability, crawl frontier telemetry, shard generation manifests, query latency analytics, and ranking diagnostics for Oozly Search."
};

export default function StudioRootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body className={`${inter.variable} ${robotoMono.variable}`}>{children}</body>
    </html>
  );
}
