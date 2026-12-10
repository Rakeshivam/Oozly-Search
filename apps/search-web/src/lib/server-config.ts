/**
 * Server-side environment configuration for Search Web BFF Route Handlers.
 * Never import this file from Client Components.
 */
export function getQueryCoordinatorUrl(): string {
  const configured = process.env.OOZLY_QUERY_COORDINATOR_URL?.trim();
  return (configured && configured.length > 0 ? configured : "http://localhost:8086").replace(/\/+$/, "");
}

export function buildInternalServiceHeaders(): HeadersInit {
  const headers: Record<string, string> = {
    Accept: "application/json"
  };
  const token = process.env.OOZLY_INTERNAL_API_TOKEN?.trim();
  if (token) {
    headers["X-Internal-Token"] = token;
  }
  return headers;
}
