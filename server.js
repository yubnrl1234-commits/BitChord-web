// server.js — Node 18+ adapter: node:http request/response <-> Fetch API.
import http from "node:http";
import { readFile } from "node:fs/promises";
import { Readable } from "node:stream";
import handler from "./handler.js";

const PORT = Number(process.env.PORT) || 8787;
const HOST = "0.0.0.0";
const INDEX_FILE = new URL("./index.html", import.meta.url);
const WX_DIR = new URL("./web-extractor/dist/", import.meta.url);
const WX_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".mjs": "text/javascript; charset=utf-8",
  ".wasm": "application/wasm",
  ".map": "application/json; charset=utf-8",
};
const HOP_BY_HOP = new Set(["connection", "keep-alive", "proxy-authenticate",
  "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade"]);

function toHeaders(raw) {
  const headers = new Headers();
  for (const name of Object.keys(raw)) {
    if (HOP_BY_HOP.has(name.toLowerCase())) continue;
    const value = raw[name];
    if (value === undefined) continue;
    for (const item of Array.isArray(value) ? value : [value]) headers.append(name, item);
  }
  return headers;
}

function wxContentType(name) {
  const dot = name.lastIndexOf(".");
  const type = dot === -1 ? undefined : WX_TYPES[name.slice(dot).toLowerCase()];
  return type || "application/octet-stream";
}

const server = http.createServer(async (req, res) => {
  let status = 500;
  try {
    // GET /wx/<path> serves the wasm extractor build from web-extractor/dist.
    const pathname = req.url.split("?")[0];
    if (req.method === "GET" && pathname.startsWith("/wx/")) {
      let relativePath;
      try {
        relativePath = decodeURIComponent(pathname.slice("/wx/".length));
      } catch {
        relativePath = "..";
      }
      if (relativePath === "" || relativePath.endsWith("/")) relativePath += "index.html";
      if (relativePath.includes("..")) {
        status = 400;
        res.writeHead(400, { "content-type": "application/json" });
        res.end(JSON.stringify({ error: "invalid path" }));
        return;
      }
      try {
        const body = await readFile(new URL(relativePath, WX_DIR));
        status = 200;
        res.writeHead(200, {
          "content-type": wxContentType(relativePath),
          "content-length": body.length,
        });
        res.end(body);
      } catch {
        status = 404;
        res.writeHead(404, { "content-type": "application/json" });
        res.end(JSON.stringify({ error: "not found" }));
      }
      return;
    }

    // GET / serves the test page; every other path goes to handler.js.
    if (req.method === "GET" && pathname === "/") {
      const html = await readFile(INDEX_FILE, "utf8");
      status = 200;
      res.writeHead(200, {
        "content-type": "text/html; charset=utf-8",
        "content-length": Buffer.byteLength(html),
      });
      res.end(html);
      return;
    }

    const hasBody = req.method !== "GET" && req.method !== "HEAD";
    const request = new Request("http://" + (req.headers.host || HOST + ":" + PORT) + req.url, {
      method: req.method,
      headers: toHeaders(req.headers),
      body: hasBody ? Readable.toWeb(req) : undefined,
      duplex: "half",
    });

    const response = await handler(request);
    status = response.status;

    const outHeaders = {};
    response.headers.forEach((value, name) => {
      if (name.toLowerCase() !== "set-cookie") outHeaders[name] = value;
    });
    res.writeHead(status, outHeaders);

    if (response.body) {
      Readable.fromWeb(response.body).pipe(res);
    } else {
      res.end();
    }
  } catch (err) {
    status = 500;
    if (!res.headersSent) res.writeHead(500, { "content-type": "application/json" });
    res.end(JSON.stringify({ error: err instanceof Error ? err.message : String(err) }));
  } finally {
    console.log(req.method + " " + req.url + " -> " + status);
  }
});

server.listen(PORT, HOST, () => {
  console.log("listening on http://" + HOST + ":" + PORT);
});