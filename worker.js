/**
 * worker.js — single-file Cloudflare Worker build of handler.js.
 *
 * Paste this whole file into the Cloudflare Workers dashboard editor.
 * It has no imports: everything handler.js needs is inlined here.
 *
 * Routes:
 *   GET     /ping                 -> 204 + CORS headers
 *   OPTIONS (any path)            -> 204 CORS preflight
 *   GET     /proxy?url=<encoded>  -> proxied upstream response (allowlisted hosts)
 *   POST    /proxy?url=<encoded>  -> proxied upstream request with streamed body
 *   other methods                 -> 405 JSON
 *   unknown path                  -> 404 JSON
 */

const ALLOWED_HOSTS = new Set([
  "youtube.com",
  "www.youtube.com",
  "music.youtube.com",
  "youtubei.googleapis.com",
]);

const ALLOWED_METHODS = new Set(["GET", "POST", "OPTIONS"]);

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers":
    "Range, Content-Type, X-Proxy-User-Agent, X-Goog-Visitor-Id, " +
    "X-Goog-Api-Format-Version, X-Youtube-Client-Name, X-Youtube-Client-Version",
  "Access-Control-Expose-Headers": "Content-Length, Content-Range, Accept-Ranges",
};

// Always forwarded verbatim (lowercase, as Headers compares names that way).
const FORWARD_REQUEST_HEADERS = ["content-type", "range", "user-agent"];

// Forwarded by prefix; these also carry the X-Goog-/X-Youtube- client identity.
const FORWARD_REQUEST_HEADER_PREFIXES = ["x-goog-", "x-youtube-"];

// Never forwarded, whatever the caller sends.
const BLOCKED_REQUEST_HEADERS = new Set([
  "cookie",
  "authorization",
  "x-proxy-user-agent",
]);

// Never copied from the upstream response: the body is passed through as-is,
// so encoding/length/framing headers from upstream would be wrong or harmful.
const DROPPED_RESPONSE_HEADERS = new Set([
  "content-encoding",
  "content-length",
  "transfer-encoding",
  "connection",
  "keep-alive",
  "set-cookie",
]);

function corsHeaders(extra) {
  const headers = new Headers(CORS_HEADERS);
  if (extra) {
    for (const name of Object.keys(extra)) headers.set(name, extra[name]);
  }
  return headers;
}

function jsonError(status, message, extra) {
  return new Response(JSON.stringify({ error: message }), {
    status,
    headers: corsHeaders(Object.assign({ "Content-Type": "application/json" }, extra)),
  });
}

function isAllowedHost(hostname) {
  const host = hostname.toLowerCase();
  return ALLOWED_HOSTS.has(host) || host.endsWith(".youtube.com");
}

function isGooglevideoHost(hostname) {
  const host = hostname.toLowerCase();
  return host === "googlevideo.com" || host.endsWith(".googlevideo.com");
}

function shouldForwardHeader(name) {
  if (BLOCKED_REQUEST_HEADERS.has(name)) return false;
  if (FORWARD_REQUEST_HEADERS.includes(name)) return true;
  return FORWARD_REQUEST_HEADER_PREFIXES.some((prefix) => name.startsWith(prefix));
}

async function handleProxy(request, url) {
  const rawTarget = url.searchParams.get("url");
  if (!rawTarget) return jsonError(400, "Missing url query parameter");

  let target;
  try {
    target = new URL(rawTarget);
  } catch {
    return jsonError(400, "Invalid url query parameter");
  }

  if (target.protocol !== "https:") {
    return jsonError(403, "Only https URLs can be proxied");
  }

  if (isGooglevideoHost(target.hostname)) {
    return jsonError(403, "Host not allowed: googlevideo.com");
  }

  if (!isAllowedHost(target.hostname)) {
    return jsonError(403, "Host not allowed: " + target.hostname);
  }

  const forwardHeaders = new Headers();
  request.headers.forEach((value, name) => {
    const lower = name.toLowerCase();
    if (shouldForwardHeader(lower)) forwardHeaders.set(lower, value);
  });

  // X-Proxy-User-Agent is the caller's way to set the upstream User-Agent; the
  // header itself is never forwarded, only its value, and it wins over any
  // User-Agent the caller also sent.
  const userAgentOverride = request.headers.get("x-proxy-user-agent");
  if (userAgentOverride) forwardHeaders.set("user-agent", userAgentOverride);

  const method = request.method.toUpperCase();
  // POST bodies are streamed through untouched: no buffering, no parsing.
  const init = {
    method,
    headers: forwardHeaders,
    redirect: "follow",
  };
  if (method !== "GET" && method !== "HEAD" && request.body) {
    init.body = request.body;
    init.duplex = "half";
  }

  let upstream;
  try {
    // globalThis.fetch: the default export below is also named `fetch`.
    upstream = await globalThis.fetch(target.toString(), init);
  } catch (err) {
    const reason = err && err.message ? err.message : "unknown error";
    return jsonError(502, "Upstream fetch failed: " + reason);
  }

  const responseHeaders = new Headers();
  upstream.headers.forEach((value, name) => {
    if (DROPPED_RESPONSE_HEADERS.has(name.toLowerCase())) return;
    responseHeaders.set(name, value);
  });
  for (const name of Object.keys(CORS_HEADERS)) {
    responseHeaders.set(name, CORS_HEADERS[name]);
  }

  const bodyless = upstream.status === 204 || upstream.status === 304;
  return new Response(bodyless ? null : upstream.body, {
    status: upstream.status,
    headers: responseHeaders,
  });
}

async function handle(request) {
  const url = new URL(request.url);
  const method = request.method.toUpperCase();

  if (!ALLOWED_METHODS.has(method)) {
    return jsonError(405, "Method not allowed", {
      Allow: "GET, POST, OPTIONS",
    });
  }

  if (method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  if (method === "GET" && url.pathname === "/ping") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  if ((method === "GET" || method === "POST") && url.pathname === "/proxy") {
    return handleProxy(request, url);
  }

  return jsonError(404, "Not found");
}

export default {
  fetch(request) {
    return handle(request);
  },
};
