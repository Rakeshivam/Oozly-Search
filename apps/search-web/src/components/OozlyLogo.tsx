import React from "react";

interface OozlyLogoProps {
  size?: "sm" | "lg";
}

export function OozlyLogo({ size = "lg" }: OozlyLogoProps) {
  const isLarge = size === "lg";
  return (
    <span className="inline-flex items-center gap-2.5 select-none">
      <svg
        width={isLarge ? 36 : 26}
        height={isLarge ? 36 : 26}
        viewBox="0 0 36 36"
        fill="none"
        xmlns="http://www.w3.org/2000/svg"
        aria-hidden="true"
      >
        <rect width="36" height="36" rx="10" fill="var(--accent-primary)" fillOpacity="0.12" />
        <circle
          cx="16"
          cy="16"
          r="7.5"
          stroke="var(--accent-primary)"
          strokeWidth="2.6"
        />
        <circle cx="16" cy="16" r="2.7" fill="var(--domain-ink)" />
        <path
          d="M21.8 21.8L27.5 27.5"
          stroke="var(--accent-primary)"
          strokeWidth="2.8"
          strokeLinecap="round"
        />
      </svg>
      <span
        className={`font-semibold tracking-tight ${
          isLarge ? "text-3xl sm:text-4xl" : "text-lg sm:text-xl"
        }`}
        style={{ color: "var(--ink-primary)" }}
      >
        Oozly<span style={{ color: "var(--accent-primary)" }}> Search</span>
      </span>
    </span>
  );
}
