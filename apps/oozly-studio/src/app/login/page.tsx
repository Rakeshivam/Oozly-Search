"use client";

import React, { useState } from "react";
import { useRouter } from "next/navigation";
import { AlertCircle, KeyRound, Lock, Shield, UserCheck } from "lucide-react";
import { loginStudio, StudioApiError } from "@/lib/studio-client";

const DEV_ACCOUNTS = [
  { role: "ADMIN", user: "admin", pass: "oozly-admin-dev", note: "Full cluster control & telemetry" },
  {
    role: "OPERATOR",
    user: "operator",
    pass: "oozly-operator-dev",
    note: "Seeds, flush, & shard reconcile"
  },
  { role: "VIEWER", user: "viewer", pass: "oozly-viewer-dev", note: "Read-only observability & diagnostics" }
];

export default function StudioLoginPage() {
  const router = useRouter();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const submitCredentials = async (userVal: string, passVal: string) => {
    setError(null);
    setSubmitting(true);
    try {
      await loginStudio(userVal, passVal);
      router.push("/");
      router.refresh();
    } catch (err) {
      if (err instanceof StudioApiError) {
        setError(err.message);
      } else {
        setError("Authentication request failed.");
      }
      setSubmitting(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center px-4 py-12">
      <div className="w-full max-w-md space-y-6">
        <div className="text-center">
          <div
            className="mx-auto mb-3 inline-flex h-12 w-12 items-center justify-center rounded-2xl border"
            style={{
              backgroundColor: "var(--studio-surface)",
              borderColor: "var(--studio-border-strong)"
            }}
          >
            <Shield className="h-6 w-6" style={{ color: "var(--studio-accent)" }} />
          </div>
          <h1 className="text-2xl font-semibold tracking-tight">
            Oozly <span style={{ color: "var(--studio-accent)" }}>Studio</span>
          </h1>
          <p className="mt-1 text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            Distributed Search Control Plane · Role-Based Operations Access
          </p>
        </div>

        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitCredentials(username, password);
          }}
          className="rounded-2xl border p-6 space-y-4"
          style={{
            backgroundColor: "var(--studio-surface)",
            borderColor: "var(--studio-border)"
          }}
        >
          {error && (
            <div
              className="flex items-start gap-2 rounded-xl border p-3 text-xs"
              style={{
                backgroundColor: "rgba(239, 68, 68, 0.12)",
                borderColor: "rgba(239, 68, 68, 0.35)",
                color: "#fca5a5"
              }}
            >
              <AlertCircle className="h-4 w-4 shrink-0 mt-0.5" />
              <span>{error}</span>
            </div>
          )}

          <div>
            <label className="mb-1.5 block text-xs font-medium" style={{ color: "var(--studio-ink-secondary)" }}>
              Username
            </label>
            <div
              className="flex items-center gap-2 rounded-xl border px-3 py-2.5"
              style={{
                backgroundColor: "var(--studio-elevated)",
                borderColor: "var(--studio-border-strong)"
              }}
            >
              <UserCheck className="h-4 w-4 shrink-0" style={{ color: "var(--studio-ink-muted)" }} />
              <input
                type="text"
                required
                autoComplete="username"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                placeholder="operator or admin"
                className="w-full bg-transparent text-sm outline-none"
              />
            </div>
          </div>

          <div>
            <label className="mb-1.5 block text-xs font-medium" style={{ color: "var(--studio-ink-secondary)" }}>
              Password
            </label>
            <div
              className="flex items-center gap-2 rounded-xl border px-3 py-2.5"
              style={{
                backgroundColor: "var(--studio-elevated)",
                borderColor: "var(--studio-border-strong)"
              }}
            >
              <Lock className="h-4 w-4 shrink-0" style={{ color: "var(--studio-ink-muted)" }} />
              <input
                type="password"
                required
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
                className="w-full bg-transparent text-sm outline-none"
              />
            </div>
          </div>

          <button
            type="submit"
            disabled={submitting}
            className="w-full rounded-xl py-2.5 text-sm font-semibold text-white transition-opacity disabled:opacity-50"
            style={{ backgroundColor: "var(--studio-accent-strong)" }}
          >
            {submitting ? "Authenticating…" : "Sign in to Studio"}
          </button>
        </form>

        <div
          className="rounded-2xl border p-4 text-xs"
          style={{
            backgroundColor: "var(--studio-surface)",
            borderColor: "var(--studio-border)"
          }}
        >
          <div className="mb-2.5 flex items-center gap-1.5 font-semibold" style={{ color: "var(--studio-ink-secondary)" }}>
            <KeyRound className="h-3.5 w-3.5" style={{ color: "var(--studio-amber)" }} />
            Local Development Accounts (click to test RBAC roles)
          </div>
          <div className="space-y-2">
            {DEV_ACCOUNTS.map((acct) => (
              <button
                key={acct.role}
                type="button"
                disabled={submitting}
                onClick={() => {
                  setUsername(acct.user);
                  setPassword(acct.pass);
                  void submitCredentials(acct.user, acct.pass);
                }}
                className="flex w-full items-center justify-between rounded-xl border px-3 py-2 text-left transition-colors hover:opacity-90"
                style={{
                  backgroundColor: "var(--studio-elevated)",
                  borderColor: "var(--studio-border)"
                }}
              >
                <div>
                  <span className="font-mono-telemetry font-semibold" style={{ color: "var(--studio-accent)" }}>
                    {acct.role}
                  </span>
                  <span className="ml-2" style={{ color: "var(--studio-ink-muted)" }}>
                    {acct.note}
                  </span>
                </div>
                <span className="font-mono-telemetry text-[11px]" style={{ color: "var(--studio-ink-secondary)" }}>
                  {acct.user}
                </span>
              </button>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}
