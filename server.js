// server.js — Node 18+ adapter: node:http request/response <-> Fetch API.
import http from "node:http";
import { Readable } from "node:stream";
import handler from "./handler.js";

const PORT = Number(process.env.PORT) || 8787;
const HOST = "0.0.0.0";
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

const server = http.createServer(async (req, res) => {
  let status = 500;
  try {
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