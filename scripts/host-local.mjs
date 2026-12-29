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
const MAX_BODY_BYTES = 262144;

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

const YTM_SEP_RE = /^[•·,&/\-–—\s]+$/;
const YTM_DUR_RE = /^\d{1,2}:\d{2}(:\d{2})?$/;
const YTM_VIEWS_RE = /(?:Aufrufe|views|Wiedergaben|plays)/i;

function joinRuns(textObj) {
  if (!textObj || typeof textObj !== "object") return "";
  if (typeof textObj.simpleText === "string" && textObj.simpleText.trim()) return textObj.simpleText.trim();
  if (!Array.isArray(textObj.runs)) return "";
  return textObj.runs.map((r) => (r && r.text) || "").join("").trim();
}

export function parseYoutubeMusicInnerTubePage(rootObj) {
  let title = "";
  const tracks = [];
  let shelfContinuation = null;
  let fallbackContinuation = null;

  function walk(node) {
    if (!node || typeof node !== "object") return;
    if (Array.isArray(node)) {
      for (const item of node) walk(item);
      return;
    }
    if (!title && node.musicResponsiveHeaderRenderer && node.musicResponsiveHeaderRenderer.title) {
      title = joinRuns(node.musicResponsiveHeaderRenderer.title);
    }
    if (!title && node.musicDetailHeaderRenderer && node.musicDetailHeaderRenderer.title) {
      title = joinRuns(node.musicDetailHeaderRenderer.title);
    }
    if (!title && node.playlistHeaderRenderer && node.playlistHeaderRenderer.title) {
      title = joinRuns(node.playlistHeaderRenderer.title);
    }

    if (node.musicResponsiveListItemRenderer) {
      const cols = node.musicResponsiveListItemRenderer.flexColumns || [];
      const colRuns = cols.map((c) => {
        const textObj = c && c.musicResponsiveListItemFlexColumnRenderer && c.musicResponsiveListItemFlexColumnRenderer.text;
        return textObj && Array.isArray(textObj.runs) ? textObj.runs.map((r) => (r && r.text) || "") : [];
      });
      const trackTitle = (colRuns[0] || []).join("").trim();
      const artistRuns = (colRuns[1] || [])
        .map((s) => s.trim())
        .filter((s) => s && !YTM_SEP_RE.test(s) && !YTM_DUR_RE.test(s) && !YTM_VIEWS_RE.test(s));
      const albumRuns = (colRuns[2] || [])
        .map((s) => s.trim())
        .filter((s) => s && !YTM_SEP_RE.test(s) && !YTM_VIEWS_RE.test(s));
      if (trackTitle) {
        tracks.push({
          title: trackTitle,
          artist: artistRuns[0] || "",
          album: albumRuns.join(" ").trim()
        });
      }
      return;
    }

    if (node.playlistVideoRenderer) {
      const trackTitle = joinRuns(node.playlistVideoRenderer.title);
      const artist = joinRuns(node.playlistVideoRenderer.shortBylineText).replace(/\s*-\s*Topic$/i, "").trim();
      if (trackTitle) {
        tracks.push({ title: trackTitle, artist, album: "" });
      }
      return;
    }

    const cmdToken = node.continuationEndpoint && node.continuationEndpoint.continuationCommand && node.continuationEndpoint.continuationCommand.token;
    if (cmdToken && !shelfContinuation) {
      shelfContinuation = cmdToken;
    }
    const nextDataToken = node.nextContinuationData && node.nextContinuationData.continuation;
    if (nextDataToken && !fallbackContinuation) {
      fallbackContinuation = nextDataToken;
    }

    for (const v of Object.values(node)) walk(v);
  }

  walk(rootObj);
  return { title, tracks, nextContinuation: shelfContinuation || fallbackContinuation };
}

export async function fetchYoutubeMusicPlaylist(rawListId, fetchFn = fetch) {
  const listId = String(rawListId || "").trim().replace(/[^A-Za-z0-9_-]/g, "").slice(0, 120);
  if (listId.length < 8) {
    throw new Error("Ungültige YouTube-Music-Playlist-ID.");
  }
  const browseId = listId.startsWith("VL") ? listId : `VL${listId}`;
  const tracks = [];
  const seen = new Set();
  let title = "";
  let continuation = null;

  for (let page = 0; page < 6; page++) {
    const body = {
      context: {
        client: {
          clientName: "WEB_REMIX",
          clientVersion: "1.20240501.01.00",
          hl: "de",
          gl: "DE"
        }
      }
    };
    if (page === 0) body.browseId = browseId;
    else if (continuation) body.continuation = continuation;

    const resp = await fetchFn("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Origin": "https://music.youtube.com",
        "Referer": "https://music.youtube.com/"
      },
      body: JSON.stringify(body)
    });
    if (!resp.ok) {
      throw new Error(`YouTube Music antwortete mit HTTP ${resp.status}.`);
    }
    const json = await resp.json();
    const parsed = parseYoutubeMusicInnerTubePage(json);
    if (!title && parsed.title) title = parsed.title;
    for (const t of parsed.tracks) {
      const key = `${t.artist.toLowerCase()}::${t.title.toLowerCase()}`;
      if (t.title && !seen.has(key)) {
        seen.add(key);
        tracks.push(t);
        if (tracks.length >= 500) break;
      }
    }
    continuation = parsed.nextContinuation;
    if (!continuation || tracks.length >= 500) break;
  }

  return { title: title || "YouTube Music Playlist", tracks };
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

    if (rel === "__tuneline_ytm") {
      if (req.method !== "GET") {
        res.writeHead(405, { "Content-Type": "text/plain; charset=utf-8" });
        res.end("Method Not Allowed");
        return;
      }
      try {
        const parsedUrl = new URL(req.url || "/", "http://127.0.0.1");
        const listId = parsedUrl.searchParams.get("list") || "";
        const result = await fetchYoutubeMusicPlaylist(listId);
        sendJson(res, 200, { ok: true, title: result.title, tracks: result.tracks });
      } catch (err) {
        sendJson(res, 400, { ok: false, error: (err && err.message) || "YouTube-Music-Playlist konnte nicht geladen werden." });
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
