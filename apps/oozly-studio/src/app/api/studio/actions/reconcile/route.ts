import { NextRequest, NextResponse } from "next/server";
import { buildInternalAuthHeaders, getStudioServiceUrls } from "@/lib/server-config";
import { requireApiSession } from "@/lib/session";

export async function POST(request: NextRequest) {
  const auth = await requireApiSession("OPERATOR");
  if (!auth.ok) {
    return auth.response;
  }

  const body = (await request.json().catch(() => ({}))) as {
    shardId?: unknown;
    reason?: unknown;
  };
  const shardId = typeof body.shardId === "number" ? body.shardId : Number(body.shardId);
  if (!Number.isInteger(shardId) || shardId < 0 || shardId > 64) {
    return NextResponse.json(
      { error: "INVALID_SHARD", message: "Valid integer shardId is required." },
      { status: 400 }
    );
  }
  const reason =
    typeof body.reason === "string" && body.reason.trim()
      ? `${body.reason.trim()} (by ${auth.user.username})`
      : `studio-reconcile (by ${auth.user.username})`;

  try {
    const res = await fetch(
      `${getStudioServiceUrls().indexManager}/api/v1/admin/reconcile/shard/${shardId}?reason=${encodeURIComponent(
        reason
      )}`,
      {
        method: "POST",
        headers: buildInternalAuthHeaders(),
        cache: "no-store"
      }
    );
    const payload = await res.json().catch(() => ({}));
    return NextResponse.json(payload, { status: res.status });
  } catch {
    return NextResponse.json(
      {
        error: "INDEX_MANAGER_UNREACHABLE",
        message: "Unable to contact Index Manager to schedule shard reconciliation."
      },
      { status: 502 }
    );
  }
}
