/**
 * handler.js — web-standard request handler (Request/Response/URL/Headers only).
 *
 * Routes:
 *   GET     /ping                 -> 204 + CORS headers
 *   OPTIONS (any path)            -> 204 CORS preflight
 *   GET     /proxy?url=<encoded>  -> proxied upstream response (allowlisted hosts)
 *   anything else                 -> 404 JSON
 */

const ALLOWED_HOSTS = new Set([
  "youtube.com",
  "music.youtube.com",
  "youtubei.googleapis.com",
]);

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Range, Content-Type",
  "Access-Control-Expose-Headers": "Content-Length, Content-Range, Accept-Ranges",
};

const FORWARD_REQUEST_HEADERS = ["range", "content-type", "user-agent"];

function corsHeaders(extra) {
  const headers = new Headers(CORS_HEADERS);
  if (extra) {
    for (const name of Object.keys(extra)) headers.set(name, extra[name]);
  }
  return headers;
}

function jsonError(status, message) {
  return new Response(JSON.stringify({ error: message }), {
    status,
    headers: corsHeaders({ "Content-Type": "application/json" }),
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
  for (const name of FORWARD_REQUEST_HEADERS) {
    const value = request.headers.get(name);
    if (value !== null) forwardHeaders.set(name, value);
  }

  let upstream;
  try {
    // globalThis.fetch: the default export below is also named `fetch`.
    upstream = await globalThis.fetch(target.toString(), {
      method: "GET",
      headers: forwardHeaders,
      redirect: "follow",
    });
  } catch (err) {
    const reason = err && err.message ? err.message : "unknown error";
    return jsonError(502, "Upstream fetch failed: " + reason);
  }

  const responseHeaders = new Headers();
  upstream.headers.forEach((value, name) => {
    if (name.toLowerCase() === "set-cookie") return;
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

export default async function fetch(request) {
  const url = new URL(request.url);
  const method = request.method.toUpperCase();

  if (method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  if (method === "GET" && url.pathname === "/ping") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  if (method === "GET" && url.pathname === "/proxy") {
    return handleProxy(request, url);
  }

  return jsonError(404, "Not found");
}