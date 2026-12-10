import { NextRequest } from "next/server";
import { requireApiSession } from "@/lib/session";
import { collectStudioTelemetrySnapshot } from "@/lib/studio-aggregator";

export const dynamic = "force-dynamic";

export async function GET(request: NextRequest) {
  const auth = await requireApiSession("VIEWER");
  if (!auth.ok) {
    return auth.response;
  }

  const encoder = new TextEncoder();

  const stream = new ReadableStream({
    async start(controller) {
      let closed = false;
      let timer: ReturnType<typeof setInterval> | null = null;
      let keepAlive: ReturnType<typeof setInterval> | null = null;

      const closeStream = () => {
        if (closed) {
          return;
        }
        closed = true;
        if (timer) clearInterval(timer);
        if (keepAlive) clearInterval(keepAlive);
        try {
          controller.close();
        } catch {
          // Ignore already closed stream
        }
      };

      request.signal.addEventListener("abort", closeStream, { once: true });

      const pushTelemetry = async () => {
        if (closed) return;
        try {
          const snapshot = await collectStudioTelemetrySnapshot();
          if (closed) return;
          const frame = `event: telemetry\ndata: ${JSON.stringify(snapshot)}\n\n`;
          controller.enqueue(encoder.encode(frame));
        } catch {
          // Stream stays open unless client disconnects
        }
      };

      await pushTelemetry();

      timer = setInterval(() => {
        void pushTelemetry();
      }, 3000);

      keepAlive = setInterval(() => {
        if (!closed) {
          try {
            controller.enqueue(encoder.encode(": keepalive\n\n"));
          } catch {
            closeStream();
          }
        }
      }, 15000);
    }
  });

  return new Response(stream, {
    headers: {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-cache, no-transform",
      Connection: "keep-alive"
    }
  });
}
