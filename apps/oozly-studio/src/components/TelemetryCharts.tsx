"use client";

import React, { useId, type ReactNode } from "react";

export interface SeriesConfig {
  key: string;
  label: string;
  color: string;
  values: number[];
}

interface ChartPoint {
  x: number;
  y: number;
  val: number;
}

function createSmoothPath(points: ChartPoint[]) {
  if (points.length < 3) {
    return points
      .map((point, index) => `${index === 0 ? "M" : "L"} ${point.x.toFixed(1)} ${point.y.toFixed(1)}`)
      .join(" ");
  }

  return points
    .map((point, index) => {
      if (index === 0) return `M ${point.x.toFixed(1)} ${point.y.toFixed(1)}`;

      const previous = points[index - 1];
      const next = points[Math.min(index + 1, points.length - 1)];
      const control1X = previous.x + (point.x - previous.x) / 3;
      const control1Y = previous.y + (point.y - previous.y) / 3;
      const control2X = point.x - (next.x - previous.x) / 6;
      const control2Y = point.y - (next.y - previous.y) / 6;

      return `C ${control1X.toFixed(1)} ${control1Y.toFixed(1)} ${control2X.toFixed(1)} ${control2Y.toFixed(1)} ${point.x.toFixed(1)} ${point.y.toFixed(1)}`;
    })
    .join(" ");
}

interface AreaTelemetryChartProps {
  title: string;
  subtitle?: string;
  labels: string[];
  series: SeriesConfig[];
  unit?: string;
  emptyMessage?: string;
  footer?: ReactNode;
}

export function AreaTelemetryChart({
  title,
  subtitle,
  labels,
  series,
  unit = "",
  emptyMessage = "Waiting for live telemetry snapshots…",
  footer
}: AreaTelemetryChartProps) {
  const gradPrefix = useId().replace(/:/g, "");
  const pointCount = labels.length;

  const allValues = series.flatMap((s) => s.values).filter((v) => Number.isFinite(v));
  const maxVal = allValues.length > 0 ? Math.max(1, ...allValues) : 1;

  const width = 560;
  const height = 128;
  const padL = 42;
  const padR = 8;
  const padT = 8;
  const padB = 20;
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
      className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div>
        <h3 className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">{title}</h3>
        {subtitle && (
          <p className="mt-1.5 text-[10px] leading-none" style={{ color: "var(--studio-ink-secondary)" }}>
            {subtitle}
          </p>
        )}
      </div>

      {pointCount === 0 ? (
        <div
          className="flex h-[100px] items-center justify-center rounded-[7px] border border-dashed text-xs"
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
                <stop offset="0%" stopColor={s.color} stopOpacity="0.08" />
                <stop offset="100%" stopColor={s.color} stopOpacity="0" />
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
                  stroke="#e2e8f0"
                  strokeWidth="1"
                />
                <text
                  x={padL - 8}
                  y={y + 3}
                  textAnchor="end"
                  fontSize="8"
                  fill="#475569"
                >
                  {tickVal}{unit}
                </text>
              </g>
            );
          })}

          {series.map((s) => {
            const coords = toCoords(s.values);
            if (coords.length === 0) return null;
            const linePath = createSmoothPath(coords);
            const areaPath = `${linePath} L ${coords[coords.length - 1].x.toFixed(1)} ${(
              padT + plotH
            ).toFixed(1)} L ${coords[0].x.toFixed(1)} ${(padT + plotH).toFixed(1)} Z`;

            return (
              <g key={s.key}>
                <path d={areaPath} fill={`url(#${gradPrefix}-${s.key})`} />
                <path
                  d={linePath}
                  fill="none"
                  stroke={s.color}
                  strokeWidth="1.75"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
                {coords.length === 1 && (
                  <circle cx={coords[0].x} cy={coords[0].y} r="3.5" fill={s.color} />
                )}
              </g>
            );
          })}

          {labels.length > 0 && (
            <>
              <text x={padL} y={height - 5} fontSize="8" fill="#475569">
                {labels[0]}
              </text>
              {labels.length > 2 && (
                <text
                  x={padL + plotW / 2}
                  y={height - 5}
                  textAnchor="middle"
                  fontSize="8"
                  fill="#475569"
                >
                  {labels[Math.floor(labels.length / 2)]}
                </text>
              )}
              <text x={padL + plotW} y={height - 5} textAnchor="end" fontSize="8" fill="#475569">
                {labels[labels.length - 1]}
              </text>
            </>
          )}
        </svg>
      )}
      <div className="flex flex-wrap items-center gap-[12px] text-[8px]">
        {series.map((item) => (
          <span key={item.key} className="inline-flex items-center gap-[4px] text-[var(--studio-ink-secondary)]">
            <span className="h-[6px] w-[6px] rounded-full" style={{ backgroundColor: item.color }} />
            {item.label}
          </span>
        ))}
      </div>
      {footer}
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
      className="rounded-[9px] border p-[14px]"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div className="mb-3">
        <h3 className="text-[13px] font-semibold">{title}</h3>
        {subtitle && (
          <p className="text-[10px]" style={{ color: "var(--studio-ink-secondary)" }}>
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
