import { NextRequest, NextResponse } from "next/server";
import { buildInternalAuthHeaders, getStudioServiceUrls } from "@/lib/server-config";
import { requireApiSession } from "@/lib/session";

export async function POST(request: NextRequest) {
  const auth = await requireApiSession("VIEWER");
  if (!auth.ok) {
    return auth.response;
  }

  const body = (await request.json().catch(() => ({}))) as {
    query?: unknown;
    profile?: unknown;
    topK?: unknown;
  };
  const query = typeof body.query === "string" ? body.query.trim() : "";
  if (!query) {
    return NextResponse.json(
      { error: "MISSING_QUERY", message: "Diagnostic query string is required." },
      { status: 400 }
    );
  }

  const profile =
    typeof body.profile === "string" && body.profile.trim()
      ? body.profile.trim()
      : "FULL_COMPOSITE";
  const topK =
    typeof body.topK === "number" && Number.isInteger(body.topK)
      ? Math.max(1, Math.min(30, body.topK))
      : 10;

  const qs = new URLSearchParams({
    q: query,
    page: "1",
    pageSize: String(topK),
    profile,
    explain: "true",
    partialPolicy: "ALLOW_PARTIAL"
  });

  try {
    const res = await fetch(
      `${getStudioServiceUrls().queryCoordinator}/api/v1/search?${qs.toString()}`,
      {
        method: "GET",
        headers: buildInternalAuthHeaders(),
        cache: "no-store"
      }
    );
    const payload = await res.json().catch(() => ({}));
    return NextResponse.json(payload, { status: res.status });
  } catch {
    return NextResponse.json(
      {
        error: "COORDINATOR_UNREACHABLE",
        message: "Unable to contact Query Coordinator for ranking diagnostics."
      },
      { status: 502 }
    );
  }
}
