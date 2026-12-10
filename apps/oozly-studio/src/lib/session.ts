import { cookies } from "next/headers";
import { NextResponse } from "next/server";
import {
  getSessionSecret,
  hasRequiredRole,
  STUDIO_SESSION_COOKIE,
  verifySessionToken
} from "./auth.ts";
import type { StudioRole, StudioSessionUser } from "./types.ts";

export async function getServerSession(): Promise<StudioSessionUser | null> {
  const cookieStore = await cookies();
  const raw = cookieStore.get(STUDIO_SESSION_COOKIE)?.value;
  try {
    return verifySessionToken(raw, getSessionSecret());
  } catch {
    return null;
  }
}

export async function requireApiSession(
  requiredRole: StudioRole = "VIEWER"
): Promise<
  | { ok: true; user: StudioSessionUser }
  | { ok: false; response: NextResponse }
> {
  const user = await getServerSession();
  if (!user) {
    return {
      ok: false,
      response: NextResponse.json(
        { error: "UNAUTHORIZED", message: "Studio authentication required." },
        { status: 401 }
      )
    };
  }
  if (!hasRequiredRole(user.role, requiredRole)) {
    return {
      ok: false,
      response: NextResponse.json(
        {
          error: "FORBIDDEN",
          message: `Role '${user.role}' lacks required permission '${requiredRole}'.`
        },
        { status: 403 }
      )
    };
  }
  return { ok: true, user };
}
