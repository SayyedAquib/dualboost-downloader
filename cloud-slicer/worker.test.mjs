import test from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.js";

function withMockFetch(impl, fn) {
  const original = globalThis.fetch;
  globalThis.fetch = impl;
  return Promise.resolve()
    .then(fn)
    .finally(() => {
      globalThis.fetch = original;
    });
}

test("unauthenticated request returns 401 before running any DoH lookup", async () => {
  let fetchCalls = 0;
  await withMockFetch(async () => {
    fetchCalls++;
    return new Response(JSON.stringify({ Status: 0, Answer: [] }), { status: 200 });
  }, async () => {
    const req = new Request("https://slicer.example/slice?url=https://evil.example/file.bin");
    const res = await worker.fetch(req, { SECRET_KEY: "topsecret" });
    assert.equal(res.status, 401);
    assert.equal(fetchCalls, 0, "DoH must not run before X-Slicer-Key authentication");
  });
});

test("missing SECRET_KEY returns generic 500 without leaking env variable name", async () => {
  let fetchCalls = 0;
  await withMockFetch(async () => {
    fetchCalls++;
    throw new Error("Should not call fetch");
  }, async () => {
    const req = new Request("https://slicer.example/slice?url=https://public.example/file.bin", {
      headers: { "X-Slicer-Key": "anything" },
    });
    const res = await worker.fetch(req, {});
    assert.equal(res.status, 500);
    const body = await res.text();
    assert.equal(body.includes("SECRET_KEY"), false, "Must not disclose internal SECRET_KEY name");
    assert.equal(fetchCalls, 0);
  });
});

test("DoH HTTP 200 with Status != 0 (SERVFAIL) fails closed with 403", async () => {
  await withMockFetch(async (url) => {
    if (String(url).includes("cloudflare-dns.com")) {
      return new Response(JSON.stringify({ Status: 2 }), { status: 200 });
    }
    return new Response("origin", { status: 200 });
  }, async () => {
    const req = new Request("https://slicer.example/slice?url=https://public.example/file.bin", {
      headers: { "X-Slicer-Key": "topsecret" },
    });
    const res = await worker.fetch(req, { SECRET_KEY: "topsecret" });
    assert.equal(res.status, 403);
  });
});

test("SSRF blocks multicast IPv4, IPv4-compatible IPv6, Teredo, discard, and multicast IPv6", async () => {
  const blockedUrls = [
    "http://224.0.0.1/file",
    "http://[::127.0.0.1]/file",
    "http://[::7f00:1]/file",
    "http://[::a9fe:a9fe]/file",
    "http://[ff02::1]/file",
    "http://[2001:0000::1]/file",
    "http://[100::1]/file",
    "http://[64:ff9b:1::1]/file",
    "http://[0064:ff9b::1]/file",
  ];
  await withMockFetch(async () => new Response("nope", { status: 200 }), async () => {
    for (const target of blockedUrls) {
      const req = new Request(`https://slicer.example/slice?url=${encodeURIComponent(target)}`, {
        headers: { "X-Slicer-Key": "topsecret" },
      });
      const res = await worker.fetch(req, { SECRET_KEY: "topsecret" });
      assert.equal(res.status, 403, `Expected 403 for ${target}, got ${res.status}`);
    }
  });
});

test("rejects disallowed HTTP methods without Range and malformed/multi-range headers", async () => {
  await withMockFetch(async (url) => {
    if (String(url).includes("cloudflare-dns.com")) {
      return new Response(JSON.stringify({ Status: 0, Answer: [{ type: 1, data: "93.184.216.34" }] }), { status: 200 });
    }
    return new Response("origin", { status: 200 });
  }, async () => {
    const postReq = new Request("https://slicer.example/slice?url=https://public.example/a.bin", {
      method: "POST",
      headers: { "X-Slicer-Key": "topsecret" },
    });
    assert.equal((await worker.fetch(postReq, { SECRET_KEY: "topsecret" })).status, 405);

    const badRangeReq = new Request("https://slicer.example/slice?url=https://public.example/a.bin", {
      headers: { "X-Slicer-Key": "topsecret", Range: "bytes=0-1,2-3" },
    });
    assert.equal((await worker.fetch(badRangeReq, { SECRET_KEY: "topsecret" })).status, 400);
  });
});

test("non-range upstream response preserves absence of Accept-Ranges, cancels redirects, and handles upstream throw with 502 CORS", async () => {
  let redirectCancelled = false;
  await withMockFetch(async (url) => {
    if (String(url).includes("cloudflare-dns.com")) {
      return new Response(JSON.stringify({ Status: 0, Answer: [{ type: 1, data: "93.184.216.34" }] }), { status: 200 });
    }
    const target = String(url);
    if (target.includes("/noranges")) {
      return new Response("ok", { status: 200 });
    }
    if (target.includes("/redirect")) {
      const stream = new ReadableStream({
        cancel() {
          redirectCancelled = true;
        },
      });
      return new Response(stream, { status: 302, headers: { Location: "http://127.0.0.1/" } });
    }
    throw new Error("connection reset");
  }, async () => {
    const noRangeRes = await worker.fetch(
      new Request("https://slicer.example/slice?url=https://public.example/noranges", {
        headers: { "X-Slicer-Key": "topsecret" },
      }),
      { SECRET_KEY: "topsecret" },
    );
    assert.equal(noRangeRes.status, 200);
    assert.equal(noRangeRes.headers.get("Accept-Ranges"), null, "Must not fabricate Accept-Ranges: bytes when upstream omitted it");

    const redirectRes = await worker.fetch(
      new Request("https://slicer.example/slice?url=https://public.example/redirect", {
        headers: { "X-Slicer-Key": "topsecret" },
      }),
      { SECRET_KEY: "topsecret" },
    );
    assert.equal(redirectRes.status, 403);
    assert.equal(redirectCancelled, true, "Redirect response body must be cancelled");

    const errRes = await worker.fetch(
      new Request("https://slicer.example/slice?url=https://public.example/boom", {
        headers: { "X-Slicer-Key": "topsecret" },
      }),
      { SECRET_KEY: "topsecret" },
    );
    assert.equal(errRes.status, 502);
    assert.equal(errRes.headers.get("Access-Control-Allow-Origin"), "*");
  });
});

test("DoH failure on only AAAA (or A) fails closed rather than silently passing", async () => {
  await withMockFetch(async (url) => {
    const s = String(url);
    if (s.includes("type=A&") || s.endsWith("type=A")) {
      return new Response(JSON.stringify({ Status: 0, Answer: [{ type: 1, data: "93.184.216.34" }] }), { status: 200 });
    }
    return new Response("upstream error", { status: 500 });
  }, async () => {
    const res = await worker.fetch(
      new Request("https://slicer.example/slice?url=https://public.example/file.bin", {
        headers: { "X-Slicer-Key": "topsecret" },
      }),
      { SECRET_KEY: "topsecret" },
    );
    assert.equal(res.status, 403);
  });
});
