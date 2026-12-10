import { NextRequest, NextResponse } from "next/server";
import { buildInternalAuthHeaders, getStudioServiceUrls } from "@/lib/server-config";
import { requireApiSession } from "@/lib/session";

export async function POST(request: NextRequest) {
  const auth = await requireApiSession("OPERATOR");
  if (!auth.ok) {
    return auth.response;
  }

  const body = (await request.json().catch(() => ({}))) as {
    urls?: unknown;
    priority?: unknown;
  };
  const urls = Array.isArray(body.urls)
    ? body.urls.filter((u): u is string => typeof u === "string" && u.trim().length > 0)
    : [];
  if (urls.length === 0) {
    return NextResponse.json(
      { error: "INVALID_SEEDS", message: "Provide at least one HTTP/HTTPS seed URL." },
      { status: 400 }
    );
  }
  const priority =
    typeof body.priority === "number" && Number.isFinite(body.priority) ? body.priority : 100;

  try {
    const res = await fetch(`${getStudioServiceUrls().crawlerCoordinator}/api/v1/seeds`, {
      method: "POST",
      headers: {
        ...buildInternalAuthHeaders(),
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ urls, priority }),
      cache: "no-store"
    });
    const payload = await res.json().catch(() => ({}));
    return NextResponse.json(payload, { status: res.status });
  } catch {
    return NextResponse.json(
      {
        error: "CRAWLER_UNREACHABLE",
        message: "Unable to contact Crawler Coordinator for seed ingestion."
      },
      { status: 502 }
    );
  }
}
