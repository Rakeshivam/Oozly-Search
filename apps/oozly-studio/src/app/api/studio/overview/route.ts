import { NextResponse } from "next/server";
import { requireApiSession } from "@/lib/session";
import { collectStudioTelemetrySnapshot } from "@/lib/studio-aggregator";

export async function GET() {
  const auth = await requireApiSession("VIEWER");
  if (!auth.ok) {
    return auth.response;
  }
  const snapshot = await collectStudioTelemetrySnapshot();
  return NextResponse.json(snapshot, {
    headers: { "Cache-Control": "no-store" }
  });
}
