import { NextRequest, NextResponse } from "next/server";
import {
  authenticateCredentials,
  getSessionSecret,
  signSessionToken,
  STUDIO_SESSION_COOKIE
} from "@/lib/auth";

export async function POST(request: NextRequest) {
  let body: { username?: unknown; password?: unknown };
  try {
    body = (await request.json()) as { username?: unknown; password?: unknown };
  } catch {
    return NextResponse.json(
      { error: "INVALID_JSON", message: "Expected JSON credentials payload." },
      { status: 400 }
    );
  }

  const username = typeof body.username === "string" ? body.username : "";
  const password = typeof body.password === "string" ? body.password : "";

  if (!username.trim() || !password) {
    return NextResponse.json(
      { error: "MISSING_CREDENTIALS", message: "Username and password are required." },
      { status: 400 }
    );
  }

  const user = authenticateCredentials(username, password);
  if (!user) {
    return NextResponse.json(
      { error: "INVALID_CREDENTIALS", message: "Invalid Studio username or password." },
      { status: 401 }
    );
  }

  const token = signSessionToken(user, getSessionSecret());
  const response = NextResponse.json({ user });
  response.cookies.set({
    name: STUDIO_SESSION_COOKIE,
    value: token,
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure: process.env.NODE_ENV === "production",
    maxAge: 8 * 60 * 60
  });
  return response;
}
