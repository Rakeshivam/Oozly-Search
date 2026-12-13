import type { CSSProperties, ReactNode } from "react";

export type StatusTone = "blue" | "green" | "amber" | "red" | "neutral";
export type FigmaAssetName = `img${string}`;

const toneColors: Record<StatusTone, string> = {
  blue: "#1a73e8",
  green: "#059669",
  amber: "#d97706",
  red: "#dc2626",
  neutral: "#475569"
};

const toneBackgrounds: Record<StatusTone, string> = {
  blue: "#eff6ff",
  green: "#ecfdf5",
  amber: "#fffbeb",
  red: "#fef2f2",
  neutral: "#f1f5f9"
};

export function FigmaIcon({
  name,
  size = 16,
  className = ""
}: {
  name: FigmaAssetName;
  size?: number;
  className?: string;
}) {
  return (
    <img
      src={`/studio-assets/${name}.svg`}
      alt=""
      aria-hidden="true"
      width={size}
      height={size}
      className={`shrink-0 ${className}`}
      draggable={false}
    />
  );
}

export function StudioLogoMark({ size = 24 }: { size?: number }) {
  return <FigmaIcon name="imgOozlyGeometricEmblem" size={size} />;
}

export function StatusPill({
  children,
  tone = "neutral",
  className = ""
}: {
  children: ReactNode;
  tone?: StatusTone;
  className?: string;
}) {
  const displayClass = /\bhidden\b/.test(className) ? "" : "inline-flex";
  return (
    <span
      className={`${displayClass} items-center gap-1.5 rounded-[10px] px-2.5 py-1 text-[10px] font-semibold ${className}`}
      style={{ backgroundColor: toneBackgrounds[tone], color: toneColors[tone] }}
    >
      {children}
    </span>
  );
}

export function MetricCard({
  label,
  value,
  detail,
  icon,
  tone = "blue",
  onClick
}: {
  label: string;
  value: string;
  detail: ReactNode;
  icon: FigmaAssetName;
  tone?: StatusTone;
  onClick?: () => void;
}) {
  const content = (
    <>
      <div className="flex items-center gap-1 text-[13px] font-semibold leading-none text-[var(--studio-ink)]">
        <FigmaIcon name={icon} size={14} />
        <span>{label}</span>
      </div>
      <p className="font-mono-telemetry text-[21px] font-semibold leading-[normal] tracking-tight text-[var(--studio-ink)] tabular-nums-metric">
        {value}
      </p>
      <span
        className="inline-flex max-w-full items-center rounded-[10px] p-[5px] text-[9px] font-semibold leading-none"
        style={{ backgroundColor: toneBackgrounds[tone], color: toneColors[tone] }}
      >
        {detail}
      </span>
    </>
  );

  const style: CSSProperties = {
    backgroundColor: "var(--studio-surface)",
    borderColor: "var(--studio-border)"
  };

  if (onClick) {
    return (
      <button
        type="button"
        onClick={onClick}
        className="studio-panel flex w-full flex-col items-start gap-[9px] rounded-[9px] p-[14px] text-left transition-colors hover:border-[var(--studio-accent)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--studio-accent)]"
        style={style}
      >
        {content}
      </button>
    );
  }

  return (
    <article className="studio-panel flex flex-col items-start gap-[9px] rounded-[9px] p-[14px]" style={style}>
      {content}
    </article>
  );
}

export function StudioTableHeading({
  icon,
  children,
  className = ""
}: {
  icon: FigmaAssetName;
  children: ReactNode;
  className?: string;
}) {
  return (
    <th className={`bg-[#f8fafc] px-2.5 py-[6px] text-left first:pl-0 last:pr-0 ${className}`}>
      <span className="inline-flex items-center gap-[3px] text-[8px] font-semibold leading-none text-[#475569]">
        <FigmaIcon name={icon} size={12} />
        {children}
      </span>
    </th>
  );
}

export interface DistributionRow {
  label: string;
  value: string;
  tone?: StatusTone;
}

export function DistributionCard({
  title,
  subtitle = "Current distribution",
  rows,
  emptyMessage = "No distribution telemetry available yet."
}: {
  title: string;
  subtitle?: string;
  rows: DistributionRow[];
  emptyMessage?: string;
}) {
  return (
    <section
      className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div>
        <h3 className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">{title}</h3>
        <p className="mt-1.5 text-[10px] leading-none text-[var(--studio-ink-secondary)]">{subtitle}</p>
      </div>
      {rows.length === 0 ? (
        <p className="py-4 text-[10px] text-[var(--studio-ink-muted)]">{emptyMessage}</p>
      ) : (
        <div className="space-y-[9px]">
          {rows.map((row) => (
            <div key={row.label} className="grid grid-cols-2 items-center gap-[5px] text-[10px]">
              <span className="truncate font-normal text-[var(--studio-ink-secondary)]">{row.label}</span>
              <span
                className="font-mono-telemetry font-medium tabular-nums-metric"
                style={{
                  color: row.tone ? toneColors[row.tone] : "var(--studio-ink)"
                }}
              >
                {row.value}
              </span>
            </div>
          ))}
        </div>
      )}
    </section>
  );
}

export function StudioTableCard({
  title,
  rightMeta,
  children,
  empty,
  emptyMessage = "No records available."
}: {
  title: string;
  rightMeta?: ReactNode;
  children: ReactNode;
  empty?: boolean;
  emptyMessage?: string;
}) {
  return (
    <section
      className="flex flex-col gap-[9px] rounded-[9px] border p-[14px]"
      style={{
        backgroundColor: "var(--studio-surface)",
        borderColor: "var(--studio-border)"
      }}
    >
      <div className="flex items-center justify-between gap-2">
        <h2 className="text-[13px] font-semibold leading-none text-[var(--studio-ink)]">{title}</h2>
        {rightMeta}
      </div>
      {empty ? (
        <p className="py-4 text-[10px] text-[var(--studio-ink-muted)]">{emptyMessage}</p>
      ) : (
        <div className="overflow-x-auto">{children}</div>
      )}
    </section>
  );
}
