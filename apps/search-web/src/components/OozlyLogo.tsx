"use client";

interface OozlyLogoProps {
  size?: "nav" | "sm" | "lg";
  variant?: "brand" | "search";
  hideWordmarkOnMobile?: boolean;
}

function OozlyEmblem({ size }: { size: "nav" | "sm" | "lg" }) {
  const prefix = size === "nav" ? "sm" : size === "sm" ? "md" : "lg";
  const boxClass =
    size === "nav"
      ? "size-[21px]"
      : size === "sm"
        ? "size-[29px]"
        : "size-[43px] sm:size-[64px]";

  return (
    <div className={`relative shrink-0 overflow-hidden ${boxClass}`} aria-hidden="true">
      <div className="absolute inset-[3.21%_50.94%_50.94%_3.21%]">
        <img
          alt=""
          className="absolute inset-0 block max-w-none size-full"
          src={`/search-assets/emblem-${prefix}-ul.svg`}
        />
      </div>
      <div
        className="absolute flex inset-[3.21%_3.21%_50.94%_50.94%] items-center justify-center"
        style={{ containerType: "size" }}
      >
        <div className="flex-none h-[100cqw] rotate-90 w-[100cqh]">
          <div className="relative size-full">
            <img
              alt=""
              className="absolute inset-0 block max-w-none size-full"
              src={`/search-assets/emblem-${prefix}-ur.svg`}
            />
          </div>
        </div>
      </div>
      <div
        className="absolute flex inset-[50.94%_3.21%_3.21%_50.94%] items-center justify-center"
        style={{ containerType: "size" }}
      >
        <div className="flex-none h-[100cqh] rotate-180 w-[100cqw]">
          <div className="relative size-full">
            <img
              alt=""
              className="absolute inset-0 block max-w-none size-full"
              src={`/search-assets/emblem-${prefix}-lr.svg`}
            />
          </div>
        </div>
      </div>
      <div
        className="absolute flex inset-[50.94%_50.94%_3.21%_3.21%] items-center justify-center"
        style={{ containerType: "size" }}
      >
        <div className="-rotate-90 flex-none h-[100cqw] w-[100cqh]">
          <div className="relative size-full">
            <img
              alt=""
              className="absolute inset-0 block max-w-none size-full"
              src={`/search-assets/emblem-${prefix}-ll.svg`}
            />
          </div>
        </div>
      </div>
    </div>
  );
}

export function OozlyLogo({
  size = "lg",
  variant = "search",
  hideWordmarkOnMobile = false
}: OozlyLogoProps) {
  if (size === "nav") {
    return (
      <div className="inline-flex items-center gap-[7px]">
        <OozlyEmblem size="nav" />
        <span className="text-[16px] font-bold leading-[21px] tracking-[-0.45px] text-[#0f172a] whitespace-nowrap">
          {variant === "brand" ? "Oozly" : "Oozly Search"}
        </span>
      </div>
    );
  }

  if (size === "sm") {
    return (
      <div className="inline-flex items-center gap-[8px]">
        <OozlyEmblem size="sm" />
        <span
          className={`${hideWordmarkOnMobile ? "hidden md:inline" : "inline"} text-[18px] font-bold leading-[24px] tracking-[-0.6px] text-[#0f172a] whitespace-nowrap`}
        >
          {variant === "brand" ? "Oozly" : "Oozly Search"}
        </span>
      </div>
    );
  }

  return (
    <div className="inline-flex items-center gap-[9px] sm:gap-[13px]">
      <OozlyEmblem size="lg" />
      <div className="inline-flex items-baseline gap-[7px] sm:gap-[11px] text-[#0f172a] whitespace-nowrap">
        <span className="text-[37px] leading-[49px] tracking-[-2.25px] sm:text-[58px] sm:leading-[72px] sm:tracking-[-3.5px] font-bold">
          Oozly
        </span>
        {variant === "search" && (
          <span className="text-[31px] leading-[41px] tracking-[-1.65px] sm:text-[48px] sm:leading-[60px] sm:tracking-[-2.5px] font-normal">
            Search
          </span>
        )}
      </div>
    </div>
  );
}
