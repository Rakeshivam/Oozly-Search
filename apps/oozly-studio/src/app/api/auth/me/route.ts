import { NextResponse } from "next/server";
import { requireApiSession } from "@/lib/session";

export async function GET() {
  const auth = await requireApiSession("VIEWER");
  if (!auth.ok) {
    return auth.response;
  }
  return NextResponse.json({ user: auth.user });
}
