import { NextRequest, NextResponse } from "next/server";
import { buildInternalServiceHeaders, getQueryCoordinatorUrl } from "@/lib/server-config";

export async function GET(request: NextRequest) {
  const searchParams = request.nextUrl.searchParams;
  const query = searchParams.get("q")?.trim() ?? "";

  if (!query) {
    return NextResponse.json(
      { error: "MISSING_QUERY", message: "Query parameter 'q' is required." },
      { status: 400 }
    );
  }

  const upstreamParams = new URLSearchParams();
  upstreamParams.set("q", query);

  const passthroughKeys = [
    "page",
    "pageSize",
    "domain",
    "dateFrom",
    "dateTo",
    "profile",
    "partialPolicy",
    "timeoutMs",
    "explain"
  ];

  for (const key of passthroughKeys) {
    const value = searchParams.get(key);
    if (value !== null && value.trim() !== "") {
      upstreamParams.set(key, value.trim());
    }
  }

  const targetUrl = `${getQueryCoordinatorUrl()}/api/v1/search?${upstreamParams.toString()}`;
  const queryId = request.headers.get("x-query-id");
  const headers = new Headers(buildInternalServiceHeaders());
  if (queryId) {
    headers.set("X-Query-Id", queryId);
  }

  const timeoutMs = Number.parseInt(searchParams.get("timeoutMs") ?? "4000", 10);
  const controller = new AbortController();
  const timer = setTimeout(
    () => controller.abort(),
    Number.isFinite(timeoutMs) ? Math.min(35000, Math.max(1000, timeoutMs + 1500)) : 5500
  );

  try {
    const upstream = await fetch(targetUrl, {
      method: "GET",
      headers,
      signal: controller.signal,
      cache: "no-store"
    });
    const text = await upstream.text();
    let payload: unknown;
    try {
      payload = text ? JSON.parse(text) : {};
    } catch {
      payload = { error: "INVALID_UPSTREAM_RESPONSE", message: text.slice(0, 200) };
    }
    return NextResponse.json(payload, { status: upstream.status });
  } catch (err) {
    const aborted = err instanceof Error && err.name === "AbortError";
    return NextResponse.json(
      {
        error: aborted ? "UPSTREAM_TIMEOUT" : "COORDINATOR_UNREACHABLE",
        message: aborted
          ? "Oozly Query Coordinator timed out before completing the distributed search."
          : "Unable to connect to Oozly Query Coordinator. Verify the coordinator service is running."
      },
      { status: aborted ? 504 : 502 }
    );
  } finally {
    clearTimeout(timer);
  }
}
