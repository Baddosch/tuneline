#!/usr/bin/env node
/**
 * TuneLine Local LAN Web Server + Local WebRTC Signaling Broker (Zero-Dependency Node.js).
 * Hosts the static `web/` folder directly in your local Wi-Fi / Hotspot network
 * without needing GitHub Pages or any external signaling cloud server.
 *
 * Usage:
 *   node scripts/host-local.mjs
 *   PORT=8080 node scripts/host-local.mjs
 */
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const WEB_DIR = path.resolve(__dirname, "..", "web");
const PREFERRED_PORT = Number(process.env.PORT) || 8080;
const MAX_BODY_BYTES = 65536;

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg"
};

export function detectLocalIpv4Addresses() {
  const ifaces = os.networkInterfaces();
  const candidates = [];
  for (const [name, list] of Object.entries(ifaces)) {
    if (!list) continue;
    const lower = name.toLowerCase();
    const priority =
      lower.startsWith("wlan") || lower.startsWith("wi-fi") || lower.startsWith("wifi") || lower.startsWith("en0") ? 0
        : lower.startsWith("en") || lower.startsWith("eth") ? 1
        : lower.includes("docker") || lower.includes("veth") || lower.includes("vbox") || lower.includes("tun") || lower.includes("utun") ? 10
        : 5;
    for (const info of list) {
      if (info && info.family === "IPv4" && !info.internal) {
        candidates.push({ priority, address: info.address });
      }
    }
  }
  candidates.sort((a, b) => a.priority - b.priority);
  return Array.from(new Set(candidates.map((c) => c.address)));
}

export function sanitizeWebPath(rawUrlPath) {
  const withoutQuery = String(rawUrlPath || "/").split("?")[0];
  let decoded = withoutQuery;
  try { decoded = decodeURIComponent(withoutQuery); } catch (_) {}
  const cleaned = decoded.replace(/\\/g, "/").replace(/^\/+/, "");
  if (!cleaned) return "index.html";
  const parts = cleaned.split("/");
  if (parts.some((p) => p === ".." || p === "." || p === "")) return null;
  return parts.join("/");
}

function normalizeRoomCode(raw) {
  return String(raw || "").toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 12);
}

function readRequestBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        req.destroy();
        reject(new Error("Body too large"));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, HEAD, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type"
  });
  res.end(body);
}

export function createLocalHostServer(webDir = WEB_DIR) {
  let boundPort = PREFERRED_PORT;
  const signalRooms = new Map(); // roomCode -> { lastActiveMs, mailboxes: Map<peer, Array<obj>> }

  const server = http.createServer(async (req, res) => {
    if (req.method === "OPTIONS") {
      res.writeHead(204, {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "GET, POST, HEAD, OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type"
      });
      res.end();
      return;
    }

    const rel = sanitizeWebPath(req.url || "/");
    if (!rel) {
      res.writeHead(403, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Forbidden");
      return;
    }

    if (rel === "__tuneline_signal") {
      try {
        const parsedUrl = new URL(req.url || "/", "http://127.0.0.1");
        const action = parsedUrl.searchParams.get("action") || "";
        const roomCode = normalizeRoomCode(parsedUrl.searchParams.get("room") || "");
        if (!roomCode) {
          sendJson(res, 400, { ok: false, error: "Missing room" });
          return;
        }
        if (req.method === "POST" && action === "create") {
          if (signalRooms.size > 32) {
            let oldestKey = null;
            let oldestTs = Infinity;
            for (const [k, v] of signalRooms.entries()) {
              if (v.lastActiveMs < oldestTs) {
                oldestTs = v.lastActiveMs;
                oldestKey = k;
              }
            }
            if (oldestKey) signalRooms.delete(oldestKey);
          }
          signalRooms.set(roomCode, { lastActiveMs: Date.now(), mailboxes: new Map() });
          sendJson(res, 200, { ok: true, room: roomCode });
          return;
        }
        if (req.method === "POST" && action === "close") {
          signalRooms.delete(roomCode);
          sendJson(res, 200, { ok: true });
          return;
        }
        if (req.method === "POST" && action === "send") {
          const room = signalRooms.get(roomCode);
          if (!room) {
            sendJson(res, 404, { ok: false, error: "Room not found" });
            return;
          }
          const toPeer = (parsedUrl.searchParams.get("to") || "").trim();
          const rawBody = await readRequestBody(req);
          if (!toPeer || !rawBody.trim()) {
            sendJson(res, 400, { ok: false, error: "Missing target or payload" });
            return;
          }
          const parsedMsg = JSON.parse(rawBody);
          room.lastActiveMs = Date.now();
          let q = room.mailboxes.get(toPeer);
          if (!q) {
            q = [];
            room.mailboxes.set(toPeer, q);
          }
          if (q.length >= 256) q.shift();
          q.push(parsedMsg);
          sendJson(res, 200, { ok: true });
          return;
        }
        if (req.method === "GET" && action === "poll") {
          const room = signalRooms.get(roomCode);
          if (!room) {
            sendJson(res, 404, { ok: false, error: "Room not found" });
            return;
          }
          const peer = (parsedUrl.searchParams.get("peer") || "").trim();
          if (!peer) {
            sendJson(res, 400, { ok: false, error: "Missing peer" });
            return;
          }
          room.lastActiveMs = Date.now();
          const q = room.mailboxes.get(peer) || [];
          room.mailboxes.set(peer, []);
          sendJson(res, 200, { ok: true, messages: q });
          return;
        }
        sendJson(res, 400, { ok: false, error: "Unsupported signaling action" });
      } catch (err) {
        sendJson(res, 400, { ok: false, error: err && err.message ? err.message : "Bad signaling request" });
      }
      return;
    }

    if (req.method !== "GET" && req.method !== "HEAD") {
      res.writeHead(405, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Method Not Allowed");
      return;
    }

    if (rel === "__tuneline_lan.json") {
      const ips = detectLocalIpv4Addresses();
      const lanBaseUrl = ips[0] ? `http://${ips[0]}:${boundPort}` : null;
      const body = JSON.stringify({
        isLocalHostServer: true,
        localSignaling: true,
        port: boundPort,
        lanBaseUrl,
        ips
      });
      res.writeHead(200, {
        "Content-Type": "application/json; charset=utf-8",
        "Cache-Control": "no-store",
        "Access-Control-Allow-Origin": "*"
      });
      res.end(req.method === "HEAD" ? "" : body);
      return;
    }

    const fullPath = path.resolve(webDir, rel);
    if (!fullPath.startsWith(webDir) || !fs.existsSync(fullPath) || fs.statSync(fullPath).isDirectory()) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }

    const ext = path.extname(fullPath).toLowerCase();
    const contentType = MIME_TYPES[ext] || "application/octet-stream";
    const cacheControl = rel.startsWith("decks/") ? "public, max-age=3600" : "no-cache";
    res.writeHead(200, {
      "Content-Type": contentType,
      "Cache-Control": cacheControl,
      "Access-Control-Allow-Origin": "*"
    });
    if (req.method === "HEAD") {
      res.end();
    } else {
      fs.createReadStream(fullPath).pipe(res);
    }
  });

  return {
    server,
    setPort(p) { boundPort = p; }
  };
}

// Start CLI server only when executed directly
const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const { server, setPort } = createLocalHostServer(WEB_DIR);
  const tryListen = (port) => {
    server.once("error", (err) => {
      if (err && err.code === "EADDRINUSE" && port < PREFERRED_PORT + 20) {
        tryListen(port + 1);
      } else {
        console.error("Konnte lokalen Server nicht starten:", err.message);
        process.exit(1);
      }
    });
    server.listen(port, "0.0.0.0", () => {
      const actualPort = server.address().port;
      setPort(actualPort);
      const ips = detectLocalIpv4Addresses();
      console.log("");
      console.log("◉ TuneLine Lokaler WLAN-Server läuft (ohne GitHub Pages)!");
      console.log(`  Host-Browser (dieses Gerät): http://localhost:${actualPort}`);
      if (ips.length > 0) {
        console.log(`  Für Freunde im selben WLAN:  http://${ips[0]}:${actualPort}`);
      } else {
        console.log("  Hinweis: Keine aktive WLAN-IP gefunden – bitte mit WLAN oder Hotspot verbinden.");
      }
      console.log("  Multiplayer läuft sofort per lokalem WebRTC + QR-Code (kein externer Signaling-Server nötig).");
      console.log("  Beenden mit Strg+C.");
      console.log("");
    });
  };
  tryListen(PREFERRED_PORT);
}
