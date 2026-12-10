import { redirect } from "next/navigation";
import { StudioWorkspace } from "@/components/StudioWorkspace";
import { getServerSession } from "@/lib/session";
import { collectStudioTelemetrySnapshot } from "@/lib/studio-aggregator";

export const dynamic = "force-dynamic";

export default async function StudioHomePage() {
  const user = await getServerSession();
  if (!user) {
    redirect("/login");
  }

  const initialSnapshot = await collectStudioTelemetrySnapshot();
  return <StudioWorkspace user={user} initialSnapshot={initialSnapshot} />;
}
