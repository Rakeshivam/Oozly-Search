import type { Metadata } from "next";
import type { ReactNode } from "react";
import "./globals.css";

export const metadata: Metadata = {
  title: "Oozly Studio — Distributed Search Control Plane",
  description:
    "Operational observability, crawl frontier telemetry, shard generation manifests, query latency analytics, and ranking diagnostics for Oozly Search."
};

export default function StudioRootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>{children}</body>
    </html>
  );
}
