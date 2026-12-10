import { NextRequest, NextResponse } from "next/server";
import { buildInternalServiceHeaders, getQueryCoordinatorUrl } from "@/lib/server-config";

export async function GET(request: NextRequest) {
  const prefix = request.nextUrl.searchParams.get("q")?.trim() ?? "";
  const limit = request.nextUrl.searchParams.get("limit") ?? "7";

  if (!prefix) {
    return NextResponse.json({ query: "", suggestions: [], tookMillis: 0 });
  }

  const targetUrl = `${getQueryCoordinatorUrl()}/api/v1/search/suggest?q=${encodeURIComponent(
    prefix
  )}&limit=${encodeURIComponent(limit)}`;

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 1200);

  try {
    const upstream = await fetch(targetUrl, {
      method: "GET",
      headers: buildInternalServiceHeaders(),
      signal: controller.signal,
      cache: "no-store"
    });
    if (!upstream.ok) {
      return NextResponse.json({ query: prefix, suggestions: [], tookMillis: 0, degraded: true });
    }
    const payload = await upstream.json();
    return NextResponse.json(payload);
  } catch {
    return NextResponse.json({ query: prefix, suggestions: [], tookMillis: 0, degraded: true });
  } finally {
    clearTimeout(timer);
  }
}
