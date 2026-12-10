import { NextResponse } from "next/server";
import { STUDIO_SESSION_COOKIE } from "@/lib/auth";

export async function POST() {
  const response = NextResponse.json({ loggedOut: true });
  response.cookies.set({
    name: STUDIO_SESSION_COOKIE,
    value: "",
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    maxAge: 0
  });
  return response;
}
