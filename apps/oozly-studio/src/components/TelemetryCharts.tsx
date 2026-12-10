"use client";

import React, { useId } from "react";

export interface SeriesConfig {
  key: string;
  label: string;
  color: string;
  values: number[];
}

interface AreaTelemetryChartProps {
  title: string;
  subtitle?: string;
  labels: string[];
  series: SeriesConfig[];
  unit?: string;
  emptyMessage?: string;
}

export function AreaTelemetryChart({
  title,
  subtitle,
  labels,
  series,
  unit = "",
  emptyMessage = "Waiting for live telemetry snapshots…"
}: AreaTelemetryChartProps) {
  const gradPrefix = useId().replace(/:/g, "");
  const pointCount = labels.length;

  const allValues = series.flatMap((s) => s.values).filter((v) => Number.isFinite(v));
  const maxVal = allValues.length > 0 ? Math.max(1, ...allValues) : 1;

  const width = 560;
  const height = 190;
  const padL = 42;
  const padR = 14;
  const padT = 16;
  const padB = 26;
  const plotW = width - padL - padR;
  const plotH = height - padT - padB;

  const toCoords = (values: number[]) =>
    values.map((val, idx) => {
      const x =
        values.length <= 1 ? padL + plotW / 2 : padL + (idx / (values.length - 1)) * plotW;
      const clamped = Math.max(0, val);
      const y = padT + plotH - (clamped / maxVal) * plotH;
      return { x, y, val };
    });

  return (
    <div
      className="rounded-2xl border p-4 sm:p-5"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <div>
          <h3 className="text-sm font-semibold">{title}</h3>
          {subtitle && (
            <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
              {subtitle}
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-3 text-xs">
          {series.map((s) => {
            const latest = s.values.length > 0 ? s.values[s.values.length - 1] : 0;
            return (
              <span key={s.key} className="inline-flex items-center gap-1.5 tabular-nums-metric">
                <span className="h-2 w-2 rounded-full" style={{ backgroundColor: s.color }} />
                <span style={{ color: "var(--studio-ink-muted)" }}>{s.label}:</span>
                <strong className="font-mono-telemetry">
                  {Number.isInteger(latest) ? latest : latest.toFixed(1)}
                  {unit}
                </strong>
              </span>
            );
          })}
        </div>
      </div>

      {pointCount === 0 ? (
        <div
          className="flex h-[190px] items-center justify-center rounded-xl border border-dashed text-xs"
          style={{ borderColor: "var(--studio-border)", color: "var(--studio-ink-muted)" }}
        >
          {emptyMessage}
        </div>
      ) : (
        <svg viewBox={`0 0 ${width} ${height}`} className="w-full overflow-visible">
          <defs>
            {series.map((s) => (
              <linearGradient
                key={s.key}
                id={`${gradPrefix}-${s.key}`}
                x1="0"
                y1="0"
                x2="0"
                y2="1"
              >
                <stop offset="0%" stopColor={s.color} stopOpacity="0.28" />
                <stop offset="100%" stopColor={s.color} stopOpacity="0.02" />
              </linearGradient>
            ))}
          </defs>

          {[0, 0.25, 0.5, 0.75, 1].map((frac) => {
            const y = padT + plotH * (1 - frac);
            const tickVal = Math.round(maxVal * frac);
            return (
              <g key={frac}>
                <line
                  x1={padL}
                  y1={y}
                  x2={padL + plotW}
                  y2={y}
                  stroke="#1e293b"
                  strokeDasharray="3 3"
                />
                <text
                  x={padL - 6}
                  y={y + 3}
                  textAnchor="end"
                  fontSize="10"
                  fill="#94a3b8"
                  className="font-mono-telemetry"
                >
                  {tickVal}
                </text>
              </g>
            );
          })}

          {series.map((s) => {
            const coords = toCoords(s.values);
            if (coords.length === 0) return null;
            const linePath = coords
              .map((c, i) => `${i === 0 ? "M" : "L"} ${c.x.toFixed(1)} ${c.y.toFixed(1)}`)
              .join(" ");
            const areaPath = `${linePath} L ${coords[coords.length - 1].x.toFixed(1)} ${(
              padT + plotH
            ).toFixed(1)} L ${coords[0].x.toFixed(1)} ${(padT + plotH).toFixed(1)} Z`;

            return (
              <g key={s.key}>
                <path d={areaPath} fill={`url(#${gradPrefix}-${s.key})`} />
                <path d={linePath} fill="none" stroke={s.color} strokeWidth="2.2" />
                {coords.length === 1 && (
                  <circle cx={coords[0].x} cy={coords[0].y} r="3.5" fill={s.color} />
                )}
              </g>
            );
          })}

          {labels.length > 0 && (
            <>
              <text x={padL} y={height - 6} fontSize="10" fill="#94a3b8">
                {labels[0]}
              </text>
              {labels.length > 2 && (
                <text
                  x={padL + plotW / 2}
                  y={height - 6}
                  textAnchor="middle"
                  fontSize="10"
                  fill="#94a3b8"
                >
                  {labels[Math.floor(labels.length / 2)]}
                </text>
              )}
              <text x={padL + plotW} y={height - 6} textAnchor="end" fontSize="10" fill="#94a3b8">
                {labels[labels.length - 1]}
              </text>
            </>
          )}
        </svg>
      )}
    </div>
  );
}

export interface BarItem {
  label: string;
  value: number;
  displayValue?: string;
  color?: string;
}

interface HorizontalBarChartProps {
  title: string;
  subtitle?: string;
  items: BarItem[];
  emptyMessage?: string;
}

export function HorizontalBarChart({
  title,
  subtitle,
  items,
  emptyMessage = "No distribution metrics recorded yet."
}: HorizontalBarChartProps) {
  const maxVal = items.length > 0 ? Math.max(1, ...items.map((i) => Math.abs(i.value))) : 1;

  return (
    <div
      className="rounded-2xl border p-4 sm:p-5"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div className="mb-3">
        <h3 className="text-sm font-semibold">{title}</h3>
        {subtitle && (
          <p className="text-xs" style={{ color: "var(--studio-ink-muted)" }}>
            {subtitle}
          </p>
        )}
      </div>

      {items.length === 0 ? (
        <div
          className="flex h-32 items-center justify-center rounded-xl border border-dashed text-xs"
          style={{ borderColor: "var(--studio-border)", color: "var(--studio-ink-muted)" }}
        >
          {emptyMessage}
        </div>
      ) : (
        <div className="space-y-3">
          {items.map((item) => {
            const pct = Math.max(2, Math.min(100, (Math.abs(item.value) / maxVal) * 100));
            return (
              <div key={item.label} className="space-y-1">
                <div className="flex items-center justify-between text-xs">
                  <span className="truncate font-medium" style={{ color: "var(--studio-ink-secondary)" }}>
                    {item.label}
                  </span>
                  <span className="font-mono-telemetry tabular-nums-metric font-semibold">
                    {item.displayValue ?? item.value.toLocaleString()}
                  </span>
                </div>
                <div
                  className="h-2 w-full overflow-hidden rounded-full"
                  style={{ backgroundColor: "var(--studio-elevated)" }}
                >
                  <div
                    className="h-full rounded-full transition-all duration-300"
                    style={{
                      width: `${pct}%`,
                      backgroundColor: item.color ?? "var(--studio-accent)"
                    }}
                  />
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
