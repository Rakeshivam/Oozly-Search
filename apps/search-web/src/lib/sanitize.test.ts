import { describe, it } from "node:test";
import assert from "node:assert/strict";
import {
  extractDisplayHost,
  resolveDateRangeFromPreset,
  sanitizeExternalHttpUrl,
  tokenizeHighlightSegments
} from "./sanitize.ts";
import { buildSearchQueryString } from "./api-client.ts";

describe("sanitizeExternalHttpUrl", () => {
  it("allows http and https URLs", () => {
    assert.equal(sanitizeExternalHttpUrl("https://docs.oozly.dev/guide?p=1"), "https://docs.oozly.dev/guide?p=1");
    assert.equal(sanitizeExternalHttpUrl("http://example.com/path"), "http://example.com/path");
  });

  it("blocks javascript:, data:, file:, and malformed URLs", () => {
    assert.equal(sanitizeExternalHttpUrl("javascript:alert(1)"), null);
    assert.equal(sanitizeExternalHttpUrl("data:text/html,<script>alert(1)</script>"), null);
    assert.equal(sanitizeExternalHttpUrl("file:///etc/passwd"), null);
    assert.equal(sanitizeExternalHttpUrl("not a url"), null);
    assert.equal(sanitizeExternalHttpUrl(null), null);
  });
});

describe("extractDisplayHost", () => {
  it("prefers explicit domain and falls back safely to hostname", () => {
    assert.equal(extractDisplayHost("https://a.example.org/test", "Docs.Oozly.Dev"), "docs.oozly.dev");
    assert.equal(extractDisplayHost("https://search.example.org/abc", null), "search.example.org");
    assert.equal(extractDisplayHost("javascript:alert(1)", null), "indexed-document");
  });
});

describe("tokenizeHighlightSegments", () => {
  it("splits text safely without HTML escaping vulnerabilities", () => {
    const segments = tokenizeHighlightSegments(
      "Oozly <script>alert(1)</script> Distributed Search engine",
      "distributed AND search"
    );
    const highlighted = segments.filter((s) => s.highlighted).map((s) => s.text.toLowerCase());
    assert.deepEqual(highlighted, ["distributed", "search"]);
    assert.equal(
      segments.map((s) => s.text).join(""),
      "Oozly <script>alert(1)</script> Distributed Search engine"
    );
  });
});

describe("resolveDateRangeFromPreset & buildSearchQueryString", () => {
  it("computes deterministic ISO date bounds", () => {
    const fixedNow = Date.UTC(2026, 5, 15, 12, 0, 0);
    const range24h = resolveDateRangeFromPreset("24h", undefined, undefined, fixedNow);
    assert.equal(range24h.dateFrom, "2026-06-14T12:00:00.000Z");

    const custom = resolveDateRangeFromPreset("custom", "2026-01-01", "2026-02-01", fixedNow);
    assert.equal(custom.dateFrom, "2026-01-01T00:00:00.000Z");
    assert.equal(custom.dateTo, "2026-02-01T23:59:59.999Z");
  });

  it("serializes paginated and filtered search parameters", () => {
    const qs = buildSearchQueryString({
      q: "inverted index",
      page: 2,
      pageSize: 20,
      domain: "oozly.dev",
      profile: "BM25F",
      partialPolicy: "ALLOW_PARTIAL",
      explain: true
    });
    assert.match(qs, /q=inverted\+index/);
    assert.match(qs, /page=2/);
    assert.match(qs, /pageSize=20/);
    assert.match(qs, /domain=oozly\.dev/);
    assert.match(qs, /profile=BM25F/);
  });
});
