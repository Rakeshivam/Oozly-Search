"use client";

import React, { useId, useState, type ReactNode } from "react";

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

function computeNiceMax(values: number[]): number {
  const rawMax = values.length > 0 ? Math.max(...values, 0) : 0;
  if (rawMax <= 0) return 4;
  if (rawMax <= 4) return Math.max(1, Math.ceil(rawMax));
  const magnitude = Math.pow(10, Math.floor(Math.log10(rawMax)));
  const normalized = rawMax / magnitude;
  const niceNormalized =
    normalized <= 1.2 ? 1.2 : normalized <= 2 ? 2 : normalized <= 4 ? 4 : normalized <= 6 ? 6 : 10;
  return niceNormalized * magnitude;
}

function formatTickValue(value: number, maxVal: number, unit: string): string {
  if (value === 0) return `0${unit}`;
  if (maxVal < 4) {
    const formatted = Number.isInteger(value) ? String(value) : value.toFixed(2).replace(/\.?0+$/, "");
    return `${formatted}${unit}`;
  }
  if (value >= 10000) {
    return `${new Intl.NumberFormat(undefined, { notation: "compact", maximumFractionDigits: 1 }).format(value)}${unit}`;
  }
  return `${Math.round(value)}${unit}`;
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
  const [hoverIdx, setHoverIdx] = useState<number | null>(null);
  const pointCount = labels.length;

  const allValues = series.flatMap((s) => s.values).filter((v) => Number.isFinite(v));
  const maxVal = computeNiceMax(allValues);

  const width = 560;
  const height = 128;
  const padL = 44;
  const padR = 10;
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

  const handleSvgMouseMove = (event: React.MouseEvent<SVGSVGElement>) => {
    if (pointCount === 0) return;
    const rect = event.currentTarget.getBoundingClientRect();
    if (rect.width <= 0) return;
    const svgX = ((event.clientX - rect.left) / rect.width) * width;
    if (pointCount === 1) {
      setHoverIdx(0);
      return;
    }
    const rel = Math.max(0, Math.min(1, (svgX - padL) / plotW));
    setHoverIdx(Math.round(rel * (pointCount - 1)));
  };

  const activeIndex = hoverIdx !== null && hoverIdx < pointCount ? hoverIdx : null;
  const hoverX =
    activeIndex !== null
      ? pointCount <= 1
        ? padL + plotW / 2
        : padL + (activeIndex / (pointCount - 1)) * plotW
      : null;

  return (
    <div
      className="relative flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div className="flex items-start justify-between gap-2">
        <div>
          <h3 className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">{title}</h3>
          {subtitle && (
            <p className="mt-1.5 text-[10px] leading-none" style={{ color: "var(--studio-ink-secondary)" }}>
              {subtitle}
            </p>
          )}
        </div>
        {activeIndex !== null && (
          <div className="flex flex-wrap items-center justify-end gap-2 rounded-[6px] border border-[#e2e8f0] bg-[#f8fafc] px-2 py-1 text-[9px] tabular-nums-metric">
            <span className="font-mono-telemetry font-semibold text-[#0f172a]">
              {labels[activeIndex]}
            </span>
            {series.map((s) => {
              const raw = s.values[activeIndex];
              const display =
                raw === undefined || !Number.isFinite(raw)
                  ? "—"
                  : unit
                    ? `${raw < 10 && !Number.isInteger(raw) ? raw.toFixed(1) : Math.round(raw)}${unit}`
                    : raw.toLocaleString();
              return (
                <span key={s.key} className="inline-flex items-center gap-1 text-[#475569]">
                  <span className="size-[6px] rounded-full" style={{ backgroundColor: s.color }} />
                  <span>{s.label}:</span>
                  <strong className="font-mono-telemetry text-[#0f172a]">{display}</strong>
                </span>
              );
            })}
          </div>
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
        <svg
          viewBox={`0 0 ${width} ${height}`}
          className="w-full overflow-visible cursor-crosshair"
          onMouseMove={handleSvgMouseMove}
          onMouseLeave={() => setHoverIdx(null)}
        >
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
            const tickVal = maxVal * frac;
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
                  {formatTickValue(tickVal, maxVal, unit)}
                </text>
              </g>
            );
          })}

          {hoverX !== null && (
            <line
              x1={hoverX}
              y1={padT}
              x2={hoverX}
              y2={padT + plotH}
              stroke="#94a3b8"
              strokeWidth="1"
              strokeDasharray="3 3"
            />
          )}

          {series.map((s) => {
            const coords = toCoords(s.values);
            if (coords.length === 0) return null;
            const linePath = createSmoothPath(coords);
            const areaPath = `${linePath} L ${coords[coords.length - 1].x.toFixed(1)} ${(
              padT + plotH
            ).toFixed(1)} L ${coords[0].x.toFixed(1)} ${(padT + plotH).toFixed(1)} Z`;
            const activePt = activeIndex !== null ? coords[activeIndex] : null;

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
                {activePt && (
                  <circle
                    cx={activePt.x}
                    cy={activePt.y}
                    r="4"
                    fill={s.color}
                    stroke="#ffffff"
                    strokeWidth="1.5"
                  />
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
