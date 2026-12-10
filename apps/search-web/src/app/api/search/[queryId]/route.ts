import { NextRequest, NextResponse } from "next/server";
import { buildInternalServiceHeaders, getQueryCoordinatorUrl } from "@/lib/server-config";

export async function DELETE(
  _request: NextRequest,
  context: { params: Promise<{ queryId: string }> }
) {
  const { queryId } = await context.params;
  if (!queryId || !queryId.trim()) {
    return NextResponse.json({ error: "INVALID_QUERY_ID" }, { status: 400 });
  }

  try {
    const upstream = await fetch(
      `${getQueryCoordinatorUrl()}/api/v1/search/${encodeURIComponent(queryId)}`,
      {
        method: "DELETE",
        headers: buildInternalServiceHeaders(),
        cache: "no-store"
      }
    );
    const data = await upstream.json().catch(() => ({ queryId, cancelled: false }));
    return NextResponse.json(data, { status: upstream.status });
  } catch {
    return NextResponse.json({ queryId, cancelled: false }, { status: 502 });
  }
}
