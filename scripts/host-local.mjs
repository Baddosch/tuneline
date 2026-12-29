#!/usr/bin/env node
/**
 * TuneLine Local LAN Web Server (Zero-Dependency Node.js).
 * Hosts the static `web/` folder directly in your local Wi-Fi / Hotspot network
 * without needing GitHub Pages. Friends scan the QR code on the Host's screen
 * and connect via WebRTC automatically!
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

export function createLocalHostServer(webDir = WEB_DIR) {
  let boundPort = PREFERRED_PORT;
  const server = http.createServer((req, res) => {
    if (req.method !== "GET" && req.method !== "HEAD") {
      res.writeHead(405, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Method Not Allowed");
      return;
    }

    const rel = sanitizeWebPath(req.url || "/");
    if (!rel) {
      res.writeHead(403, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Forbidden");
      return;
    }

    if (rel === "__tuneline_lan.json") {
      const ips = detectLocalIpv4Addresses();
      const lanBaseUrl = ips[0] ? `http://${ips[0]}:${boundPort}` : null;
      const body = JSON.stringify({
        isLocalHostServer: true,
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
      console.log("  Multiplayer läuft wie gewohnt automatisch per WebRTC + QR-Code.");
      console.log("  Beenden mit Strg+C.");
      console.log("");
    });
  };
  tryListen(PREFERRED_PORT);
}
