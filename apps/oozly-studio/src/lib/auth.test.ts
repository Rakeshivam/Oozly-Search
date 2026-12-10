import { describe, it } from "node:test";
import assert from "node:assert/strict";
import {
  authenticateCredentials,
  hasRequiredRole,
  signSessionToken,
  verifySessionToken
} from "./auth.ts";
import { canPerformOperatorActions } from "./studio-client.ts";

const TEST_SECRET = "unit-test-hmac-secret-at-least-32-chars";

describe("Studio RBAC hierarchy", () => {
  it("enforces VIEWER < OPERATOR < ADMIN permissions", () => {
    assert.equal(hasRequiredRole("VIEWER", "VIEWER"), true);
    assert.equal(hasRequiredRole("VIEWER", "OPERATOR"), false);
    assert.equal(hasRequiredRole("VIEWER", "ADMIN"), false);

    assert.equal(hasRequiredRole("OPERATOR", "VIEWER"), true);
    assert.equal(hasRequiredRole("OPERATOR", "OPERATOR"), true);
    assert.equal(hasRequiredRole("OPERATOR", "ADMIN"), false);

    assert.equal(hasRequiredRole("ADMIN", "OPERATOR"), true);
    assert.equal(hasRequiredRole("ADMIN", "ADMIN"), true);

    assert.equal(canPerformOperatorActions("VIEWER"), false);
    assert.equal(canPerformOperatorActions("OPERATOR"), true);
    assert.equal(canPerformOperatorActions("ADMIN"), true);
  });
});

describe("Session signing and tamper verification", () => {
  it("verifies authentic HMAC-SHA256 tokens and rejects tampering or expiry", () => {
    const nowSec = 1_800_000_000;
    const token = signSessionToken(
      {
        username: "operator",
        displayName: "Cluster Operator",
        role: "OPERATOR",
        expiresAt: nowSec + 3600
      },
      TEST_SECRET
    );

    const decoded = verifySessionToken(token, TEST_SECRET, nowSec);
    assert.ok(decoded);
    assert.equal(decoded.username, "operator");
    assert.equal(decoded.role, "OPERATOR");

    // Wrong secret fails
    assert.equal(verifySessionToken(token, "wrong-secret-0000000000000000000", nowSec), null);

    // Tampered payload fails
    const [, sig] = token.split(".");
    const tamperedPayload = Buffer.from(
      JSON.stringify({
        username: "operator",
        displayName: "Escalated",
        role: "ADMIN",
        expiresAt: nowSec + 3600
      })
    ).toString("base64url");
    assert.equal(verifySessionToken(`${tamperedPayload}.${sig}`, TEST_SECRET, nowSec), null);

    // Expired token fails
    assert.equal(verifySessionToken(token, TEST_SECRET, nowSec + 3601), null);
  });
});

describe("Credential verification & production fail-closed behavior", () => {
  it("authenticates configured OOZLY_STUDIO_USERS_JSON and fails closed in production if missing", () => {
    const prodEmptyEnv: NodeJS.ProcessEnv = { NODE_ENV: "production" };
    assert.equal(authenticateCredentials("admin", "oozly-admin-dev", prodEmptyEnv), null);

    const customUsersEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "production",
      OOZLY_STUDIO_USERS_JSON: JSON.stringify([
        {
          username: "sre",
          password: "correct-horse-battery-staple",
          role: "OPERATOR",
          displayName: "SRE Lead"
        }
      ])
    };
    const ok = authenticateCredentials("sre", "correct-horse-battery-staple", customUsersEnv);
    assert.ok(ok);
    assert.equal(ok.role, "OPERATOR");
    assert.equal(authenticateCredentials("sre", "wrong-password", customUsersEnv), null);
  });
});
