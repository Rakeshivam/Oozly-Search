import crypto from "node:crypto";
import type { StudioRole, StudioSessionUser } from "./types.ts";

export const STUDIO_SESSION_COOKIE = "oozly_studio_session";
const SESSION_TTL_SECONDS = 8 * 60 * 60;

export interface ConfiguredStudioUser {
  username: string;
  password: string;
  role: StudioRole;
  displayName: string;
}

const ROLE_WEIGHT: Record<StudioRole, number> = {
  VIEWER: 1,
  OPERATOR: 2,
  ADMIN: 3
};

const DEV_DEFAULT_SECRET = "oozly-studio-dev-ephemeral-secret-do-not-use-in-prod-32b";

const DEV_FALLBACK_USERS: ConfiguredStudioUser[] = [
  {
    username: "admin",
    password: "oozly-admin-dev",
    role: "ADMIN",
    displayName: "Principal Search Admin"
  },
  {
    username: "operator",
    password: "oozly-operator-dev",
    role: "OPERATOR",
    displayName: "Cluster SRE Operator"
  },
  {
    username: "viewer",
    password: "oozly-viewer-dev",
    role: "VIEWER",
    displayName: "Search Telemetry Viewer"
  }
];

export function hasRequiredRole(actualRole: StudioRole, requiredRole: StudioRole): boolean {
  return ROLE_WEIGHT[actualRole] >= ROLE_WEIGHT[requiredRole];
}

export function getSessionSecret(env: NodeJS.ProcessEnv = process.env): string {
  const configured = env.OOZLY_STUDIO_SESSION_SECRET?.trim();
  if (configured && configured.length >= 16) {
    return configured;
  }
  if (env.NODE_ENV === "production") {
    throw new Error(
      "OOZLY_STUDIO_SESSION_SECRET must be set (>= 16 chars) when running Oozly Studio in production."
    );
  }
  return DEV_DEFAULT_SECRET;
}

export function loadStudioUsers(env: NodeJS.ProcessEnv = process.env): ConfiguredStudioUser[] {
  const rawJson = env.OOZLY_STUDIO_USERS_JSON?.trim();
  if (rawJson) {
    const parsed = JSON.parse(rawJson);
    if (!Array.isArray(parsed)) {
      throw new Error("OOZLY_STUDIO_USERS_JSON must be a JSON array.");
    }
    return parsed.filter(
      (u): u is ConfiguredStudioUser =>
        Boolean(u) &&
        typeof u.username === "string" &&
        typeof u.password === "string" &&
        (u.role === "VIEWER" || u.role === "OPERATOR" || u.role === "ADMIN") &&
        typeof u.displayName === "string"
    );
  }
  if (env.NODE_ENV === "production") {
    return [];
  }
  return DEV_FALLBACK_USERS;
}

export function isDevelopmentDefaultAuthActive(env: NodeJS.ProcessEnv = process.env): boolean {
  return env.NODE_ENV !== "production" && !env.OOZLY_STUDIO_USERS_JSON?.trim();
}

function constantTimeStringEqual(a: string, b: string): boolean {
  const hashA = crypto.createHash("sha256").update(a).digest();
  const hashB = crypto.createHash("sha256").update(b).digest();
  return crypto.timingSafeEqual(hashA, hashB);
}

export function authenticateCredentials(
  username: string,
  password: string,
  env: NodeJS.ProcessEnv = process.env
): StudioSessionUser | null {
  const users = loadStudioUsers(env);
  const cleanUser = username.trim().toLowerCase();
  const matched = users.find((u) => u.username.toLowerCase() === cleanUser);
  if (!matched || !constantTimeStringEqual(matched.password, password)) {
    return null;
  }
  return {
    username: matched.username,
    displayName: matched.displayName,
    role: matched.role,
    expiresAt: Math.floor(Date.now() / 1000) + SESSION_TTL_SECONDS
  };
}

export function signSessionToken(
  user: StudioSessionUser,
  secret: string = getSessionSecret()
): string {
  const payload = Buffer.from(JSON.stringify(user), "utf8").toString("base64url");
  const signature = crypto
    .createHmac("sha256", secret)
    .update(payload)
    .digest("base64url");
  return `${payload}.${signature}`;
}

export function verifySessionToken(
  token: string | undefined | null,
  secret: string = getSessionSecret(),
  nowEpochSec: number = Math.floor(Date.now() / 1000)
): StudioSessionUser | null {
  if (!token || !token.includes(".")) {
    return null;
  }
  const parts = token.split(".");
  if (parts.length !== 2) {
    return null;
  }
  const [payload, providedSig] = parts;
  if (!payload || !providedSig) {
    return null;
  }

  const expectedSig = crypto
    .createHmac("sha256", secret)
    .update(payload)
    .digest("base64url");

  const sigBufA = Buffer.from(providedSig, "utf8");
  const sigBufB = Buffer.from(expectedSig, "utf8");
  if (sigBufA.length !== sigBufB.length || !crypto.timingSafeEqual(sigBufA, sigBufB)) {
    return null;
  }

  try {
    const parsed = JSON.parse(
      Buffer.from(payload, "base64url").toString("utf8")
    ) as StudioSessionUser;
    if (
      !parsed ||
      typeof parsed.username !== "string" ||
      typeof parsed.displayName !== "string" ||
      !(parsed.role === "VIEWER" || parsed.role === "OPERATOR" || parsed.role === "ADMIN") ||
      typeof parsed.expiresAt !== "number"
    ) {
      return null;
    }
    if (parsed.expiresAt <= nowEpochSec) {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}
