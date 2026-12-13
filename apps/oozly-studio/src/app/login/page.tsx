"use client";

import React, { useState } from "react";
import { useRouter } from "next/navigation";
import { loginStudio, StudioApiError } from "@/lib/studio-client";
import { FigmaIcon } from "@/components/StudioPrimitives";

const DEV_ACCOUNTS = [
  { role: "ADMIN", user: "admin", pass: "oozly-admin-dev" },
  { role: "OPERATOR", user: "operator", pass: "oozly-operator-dev" },
  { role: "VIEWER", user: "viewer", pass: "oozly-viewer-dev" }
] as const;

export default function StudioLoginPage() {
  const router = useRouter();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [selectedRole, setSelectedRole] = useState<(typeof DEV_ACCOUNTS)[number]["role"]>("ADMIN");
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
      setError(err instanceof StudioApiError ? err.message : "Authentication failed. Check your credentials and retry.");
      setSubmitting(false);
    }
  };

  return (
    <main className="grid min-h-screen bg-[#f8fafc] lg:grid-cols-[minmax(360px,550px)_1fr]">
      <section className="flex flex-col gap-[20px] border-b border-[#e2e8f0] bg-[#f8fafc] p-6 sm:p-[40px] lg:border-b-0 lg:border-r">
        <div className="flex w-full items-center gap-[9px] bg-white px-0.5 py-0.5">
          <FigmaIcon name="imgLoginEmblem" size={26} />
          <span className="text-[15px] font-semibold leading-normal text-[#0f172a]">Oozly Studio</span>
        </div>

        <h1 className="text-[29px] font-semibold leading-[1.2] text-[#0f172a]">
          Operational clarity for every search.
        </h1>

        <p className="text-[14px] font-normal leading-normal text-[#475569]">
          Control crawling, indexing, and ranking from one trusted workspace.
        </p>

        <span className="inline-flex w-fit items-center rounded-[10px] bg-[#eff6ff] p-[5px] text-[9px] font-semibold uppercase leading-none text-[#1a73e8]">
          OOZLY SEARCH · CONTROL PLANE
        </span>

        <ul className="flex flex-col gap-[12px]">
          {[
            [
              "Crawl with confidence",
              error
                ? "Budgets, worker leases, and clear frontier states."
                : "Domain budgets, worker leases, and clear frontier states."
            ],
            ["Index with control", "Immutable generations and replica-level health."],
            ["Search with visibility", "Latency percentiles and ranking signals in one place."]
          ].map(([title, detail]) => (
            <li key={title} className="flex items-start gap-[8px]">
              <FigmaIcon
                name={error ? "imgCrawlWithConfidenceIcon" : "imgFrame"}
                size={18}
                className="mt-0.5"
              />
              <div className="flex flex-col gap-[2px]">
                <p className="text-[12px] font-semibold leading-normal text-[#0f172a]">{title}</p>
                <p className="text-[10px] font-normal leading-normal text-[#475569]">{detail}</p>
              </div>
            </li>
          ))}
        </ul>
      </section>

      <section className="flex flex-col items-start gap-[12px] bg-[#f8fafc] p-6 sm:p-[56px]">
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void submitCredentials(username, password);
          }}
          className="flex w-full max-w-[778px] flex-col gap-[12px] rounded-[10px] border border-[#e2e8f0] bg-white p-[24px]"
        >
          <div>
            <h2 className="text-[20px] font-semibold leading-normal text-[#0f172a]">
              Sign in to Oozly Studio
            </h2>
            <p className="mt-1 text-[12px] font-normal leading-normal text-[#475569]">
              Use your organization account to continue.
            </p>
          </div>

          {error && (
            <div
              role="alert"
              className="flex items-center gap-[7px] rounded-[6px] border border-[#fecaca] bg-[#fef2f2] p-[9px] text-[10px] font-medium leading-normal text-[#dc2626]"
            >
              <FigmaIcon name="imgAuthenticationErrorIcon" size={14} />
              <span>{error}</span>
            </div>
          )}

          <label
            htmlFor="studio-username"
            className="flex flex-col gap-[6px] text-[10px] font-medium leading-normal text-[#475569]"
          >
            Email / Username
            <input
              id="studio-username"
              name="username"
              type="text"
              required
              autoComplete="username"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              placeholder="name@organization.com"
              className="h-[40px] w-full rounded-[6px] border border-[#e2e8f0] bg-white p-[10px] text-[11px] text-[#0f172a] outline-none placeholder:text-[#94a3b8] focus:border-[#1a73e8]"
            />
          </label>

          <label
            htmlFor="studio-password"
            className="flex flex-col gap-[6px] text-[10px] font-medium leading-normal text-[#475569]"
          >
            Password
            <input
              id="studio-password"
              name="password"
              type="password"
              required
              autoComplete="current-password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              placeholder="••••••••••••"
              className="h-[40px] w-full rounded-[6px] border border-[#e2e8f0] bg-white p-[10px] text-[11px] text-[#0f172a] outline-none placeholder:text-[#94a3b8] focus:border-[#1a73e8]"
            />
          </label>

          <button
            type="submit"
            disabled={submitting}
            className="inline-flex h-[40px] w-fit items-center gap-[4px] rounded-[6px] bg-[#1a73e8] p-[11px] text-[12px] font-semibold leading-none text-white transition-colors hover:bg-[#1765cc] disabled:opacity-50"
          >
            <FigmaIcon name="imgSignInIcon" size={14} />
            {submitting ? "Signing in…" : "Sign in"}
          </button>

          <div className="flex flex-col gap-[8px]">
            <p className="text-[10px] font-medium leading-normal text-[#475569]">
              Role presets
            </p>
            <div className="flex flex-wrap gap-[7px]">
              {DEV_ACCOUNTS.map((account) => {
                const active = selectedRole === account.role;
                return (
                  <button
                    key={account.role}
                    type="button"
                    disabled={submitting}
                    onClick={() => {
                      setSelectedRole(account.role);
                      setUsername(account.user);
                      setPassword(account.pass);
                      void submitCredentials(account.user, account.pass);
                    }}
                    className="rounded-[10px] p-[5px] text-[9px] font-semibold leading-none transition-colors disabled:opacity-50"
                    style={{
                      backgroundColor: active ? "#eff6ff" : "#f8fafc",
                      color: active ? "#1a73e8" : "#475569"
                    }}
                  >
                    {account.role}
                  </button>
                );
              })}
            </div>
          </div>

          <p className="text-[10px] font-normal leading-normal text-[#475569]">
            SSO enabled · Okta and Google Workspace
          </p>
        </form>

        <p className="text-[10px] font-normal leading-normal text-[#94a3b8]">
          Protected by Oozly Identity · v45
        </p>
      </section>
    </main>
  );
}
