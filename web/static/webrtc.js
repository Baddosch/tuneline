/**
 * TuneLine WebRTC Multiplayer Layer (PeerJS Star Topology).
 * - Host runs WebGameEngine + WebHostAudio locally and accepts WebRTC DataConnections via a 6-char Room Code.
 * - Players join by Room Code or QR link (?room=XXXXXX) and talk to the Host over a reliable WebRTC DataChannel.
 * - Host also gets a zero-latency Local Loopback Transport so the Host plays directly in the 1:1 Player UI.
 */
(function (root) {
  "use strict";

  const ROOM_PREFIX = "tuneline-room-";
  const ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // Excludes 0/O/1/I/L
  const PEERJS_URLS = [
    "https://cdn.jsdelivr.net/npm/peerjs@1.5.5/dist/peerjs.min.js",
    "https://unpkg.com/peerjs@1.5.5/dist/peerjs.min.js"
  ];
  const ICE_CONFIG = {
    iceServers: [
      { urls: "stun:stun.l.google.com:19302" },
      { urls: "stun:stun1.l.google.com:19302" },
      { urls: "stun:stun2.l.google.com:19302" },
      { urls: "stun:stun.cloudflare.com:3478" }
    ]
  };

  let peerJsLoadPromise = null;

  function loadPeerJs() {
    if (typeof root.Peer === "function") return Promise.resolve(root.Peer);
    if (peerJsLoadPromise) return peerJsLoadPromise;

    peerJsLoadPromise = new Promise((resolve, reject) => {
      let idx = 0;
      const tryNext = () => {
        if (idx >= PEERJS_URLS.length) {
          peerJsLoadPromise = null;
          reject(new Error("WebRTC-Bibliothek (PeerJS) konnte nicht geladen werden. Bitte Internetverbindung prüfen."));
          return;
        }
        const script = document.createElement("script");
        script.src = PEERJS_URLS[idx++];
        script.async = true;
        let done = false;
        const timer = setTimeout(() => {
          if (done) return;
          done = true;
          script.remove();
          tryNext();
        }, 8000);
        script.onload = () => {
          if (done) return;
          done = true;
          clearTimeout(timer);
          if (typeof root.Peer === "function") resolve(root.Peer);
          else {
            script.remove();
            tryNext();
          }
        };
        script.onerror = () => {
          if (done) return;
          done = true;
          clearTimeout(timer);
          script.remove();
          tryNext();
        };
        document.head.appendChild(script);
      };
      tryNext();
    });
    return peerJsLoadPromise;
  }

  function generateRoomCode(length = 6) {
    let out = "";
    for (let i = 0; i < length; i++) {
      out += ROOM_ALPHABET[Math.floor(Math.random() * ROOM_ALPHABET.length)];
    }
    return out;
  }

  function normalizeRoomCode(raw) {
    return String(raw || "")
      .toUpperCase()
      .replace(/[^A-Z0-9]/g, "")
      .slice(0, 12);
  }

  class WebRtcHostServer {
    constructor(gameEngine, audioController, callbacks = {}) {
      this.gameEngine = gameEngine;
      this.audioController = audioController;
      this.onRoomReady = callbacks.onRoomReady || (() => {});
      this.onStatusChange = callbacks.onStatusChange || (() => {});
      this.onError = callbacks.onError || (() => {});

      this.peer = null;
      this.roomCode = null;
      this.clients = new Map(); // peerId -> { conn, playerId }
      this.localSubscribers = new Set(); // { getPlayerId, onState, onStatus }
      this.destroyed = false;
    }

    async start(preferredRoomCode = null) {
      if (this.peer) {
        try { this.peer.destroy(); } catch (_) {}
        this.peer = null;
      }
      this.destroyed = false;
      this.onStatusChange({ status: "connecting", connectedPeers: 0, roomCode: null });
      const PeerCtor = await loadPeerJs();
      if (this.destroyed) return null;

      let attempts = 0;
      const attemptOpen = (code) => new Promise((resolve, reject) => {
        const peerId = ROOM_PREFIX + code;
        let peer;
        try {
          peer = new PeerCtor(peerId, { config: ICE_CONFIG, debug: 0 });
        } catch (err) {
          reject(err);
          return;
        }
        let settled = false;

        const failAttempt = (err) => {
          if (settled) return;
          settled = true;
          clearTimeout(openTimer);
          try { peer.destroy(); } catch (_) {}
          reject(err);
        };

        const openTimer = setTimeout(() => {
          const timeoutErr = new Error("Signaling-Server antwortet nicht (Zeitüberschreitung).");
          timeoutErr.type = "timeout";
          failAttempt(timeoutErr);
        }, 9000);

        peer.on("open", () => {
          if (settled) return;
          settled = true;
          clearTimeout(openTimer);
          resolve({ peer, code });
        });

        peer.on("error", (err) => {
          if (!settled) {
            failAttempt(err);
          } else if (err && err.type === "disconnected") {
            try { peer.reconnect(); } catch (_) {}
          }
        });

        // Mobile browsers frequently close/disconnect a reused WebSocket handshake
        // without emitting "error" — treat pre-open close/disconnect as retryable failure!
        peer.on("close", () => {
          if (!settled) {
            const closeErr = new Error("Verbindung zum Signaling-Server wurde vorzeitig geschlossen.");
            closeErr.type = "closed";
            failAttempt(closeErr);
          }
        });

        peer.on("disconnected", () => {
          if (!settled) {
            const discErr = new Error("Signaling-Verbindung unterbrochen.");
            discErr.type = "disconnected";
            failAttempt(discErr);
          }
        });
      });

      let chosenCode = normalizeRoomCode(preferredRoomCode) || generateRoomCode(6);
      let lastErr = null;
      while (attempts < 4) {
        if (this.destroyed) return null;
        attempts++;
        try {
          const { peer, code } = await attemptOpen(chosenCode);
          if (this.destroyed) {
            try { peer.destroy(); } catch (_) {}
            return null;
          }
          this.peer = peer;
          this.roomCode = code;
          this._bindPeerEvents(peer);
          this.onStatusChange({ status: "online", connectedPeers: this.clients.size, roomCode: code });
          this.onRoomReady(code);
          return code;
        } catch (err) {
          lastErr = err;
          const errType = err && err.type ? err.type : "";
          const retryable =
            errType === "unavailable-id" ||
            errType === "timeout" ||
            errType === "closed" ||
            errType === "disconnected" ||
            errType === "network" ||
            errType === "server-error";
          if (retryable && attempts < 4 && !this.destroyed) {
            chosenCode = generateRoomCode(6);
            await new Promise((r) => setTimeout(r, 350));
            continue;
          }
          break;
        }
      }
      const finalErr = new Error(
        (lastErr && lastErr.type === "timeout")
          ? "WebRTC-Server antwortet gerade nicht. Bitte Internetverbindung prüfen und erneut versuchen."
          : ((lastErr && lastErr.message) || "Konnte keinen neuen WebRTC-Raum starten. Bitte erneut versuchen.")
      );
      this.onStatusChange({ status: "error", connectedPeers: 0, roomCode: null });
      this.onError(finalErr);
      throw finalErr;
    }

    _bindPeerEvents(peer) {
      peer.on("connection", (conn) => {
        const entry = { conn, playerId: null };
        this.clients.set(conn.peer, entry);

        conn.on("open", () => {
          this._emitPeersCount();
          this._sendStateToEntry(entry);
        });

        conn.on("data", (msg) => {
          if (!msg || typeof msg !== "object") return;
          if (msg.type === "hello") {
            entry.playerId = msg.playerId || null;
            if (entry.playerId) {
              this.gameEngine.setPlayerConnected(entry.playerId, true);
            }
            this._sendStateToEntry(entry);
            return;
          }
          if (msg.type === "rpc") {
            const reqId = msg.reqId;
            if (msg.body && msg.body.playerId) {
              entry.playerId = msg.body.playerId;
            }
            const res = this.gameEngine.handleRpc(msg.path, msg.body, this.audioController);
            if (res && res.ok && res.playerId) {
              entry.playerId = res.playerId;
            }
            try {
              conn.send({
                type: "rpc-res",
                reqId,
                ok: !!(res && res.ok),
                data: res && res.ok ? res : null,
                error: res && !res.ok ? (res.error || "Aktion fehlgeschlagen") : null
              });
            } catch (_) {}
            this.broadcastState();
          }
        });

        const handleClose = () => {
          const removed = this.clients.get(conn.peer);
          this.clients.delete(conn.peer);
          if (removed && removed.playerId) {
            // Check if player still connected on another tab/connection
            const stillThere = Array.from(this.clients.values()).some((c) => c.playerId === removed.playerId);
            if (!stillThere) {
              this.gameEngine.setPlayerConnected(removed.playerId, false);
            }
          }
          this._emitPeersCount();
        };

        conn.on("close", handleClose);
        conn.on("error", handleClose);
      });

      peer.on("disconnected", () => {
        if (this.destroyed) return;
        this.onStatusChange({ status: "reconnecting", connectedPeers: this.clients.size, roomCode: this.roomCode });
        setTimeout(() => {
          if (!this.destroyed && this.peer && !this.peer.destroyed && this.peer.disconnected) {
            try { this.peer.reconnect(); } catch (_) {}
          }
        }, 1500);
      });
    }

    _emitPeersCount() {
      this.onStatusChange({
        status: this.peer && !this.peer.disconnected ? "online" : "reconnecting",
        connectedPeers: this.clients.size,
        roomCode: this.roomCode
      });
    }

    _sendStateToEntry(entry) {
      if (!entry || !entry.conn || !entry.conn.open) return;
      try {
        const state = this.gameEngine.buildClientState(entry.playerId, this.audioController.state);
        entry.conn.send({ type: "state", state });
      } catch (_) {}
    }

    broadcastState() {
      for (const entry of this.clients.values()) {
        this._sendStateToEntry(entry);
      }
      for (const sub of this.localSubscribers) {
        try {
          const pid = sub.getPlayerId();
          const state = this.gameEngine.buildClientState(pid, this.audioController.state);
          sub.onState(state);
        } catch (_) {}
      }
    }

    /**
     * Zero-latency Loopback Transport allowing the Web Host to play directly on the same device
     * using the exact 1:1 Player UI!
     */
    createLocalLoopbackTransport() {
      const server = this;
      return {
        async post(path, body) {
          if (path === "/api/start" || path === "/api/next" || path === "/api/play-again") {
            server.audioController.unlockFromGesture();
          }
          const res = server.gameEngine.handleRpc(path, body, server.audioController);
          if (!res || res.ok === false) {
            throw new Error((res && res.error) || "Aktion fehlgeschlagen");
          }
          server.broadcastState();
          return res;
        },
        subscribe(playerId, onState, onStatus) {
          let currentPid = playerId || null;
          const sub = {
            getPlayerId: () => {
              if (root.TuneLineClient && typeof root.TuneLineClient.getPlayerId === "function") {
                return root.TuneLineClient.getPlayerId() || currentPid;
              }
              return currentPid;
            },
            onState,
            onStatus
          };
          server.localSubscribers.add(sub);
          onStatus("online");
          // Push initial snapshot immediately
          queueMicrotask(() => {
            if (server.localSubscribers.has(sub)) {
              const state = server.gameEngine.buildClientState(sub.getPlayerId(), server.audioController.state);
              onState(state);
            }
          });
          return () => {
            server.localSubscribers.delete(sub);
          };
        },
        async fetchState(playerId) {
          return server.gameEngine.buildClientState(playerId || null, server.audioController.state);
        }
      };
    }

    stop() {
      this.destroyed = true;
      for (const entry of this.clients.values()) {
        try { entry.conn.close(); } catch (_) {}
      }
      this.clients.clear();
      this.localSubscribers.clear();
      if (this.peer) {
        try { this.peer.destroy(); } catch (_) {}
        this.peer = null;
      }
      this.roomCode = null;
    }
  }

  class WebRtcPlayerTransport {
    constructor(roomCode, callbacks = {}) {
      this.roomCode = normalizeRoomCode(roomCode);
      this.onStatusChange = callbacks.onStatusChange || (() => {});
      this.onFatalError = callbacks.onFatalError || (() => {});

      this.peer = null;
      this.conn = null;
      this.destroyed = false;
      this.reqSeq = 0;
      this.pending = new Map();
      this.subscriber = null;
      this.lastState = null;
      this.reconnectTimer = null;
      this.reconnectAttempt = 0;
      this.boundVisibility = () => {
        if (document.visibilityState === "visible" && !this.destroyed) {
          if (!this.conn || !this.conn.open) {
            this._scheduleReconnect(200);
          }
        }
      };
      document.addEventListener("visibilitychange", this.boundVisibility);
    }

    async connect() {
      if (!this.roomCode) {
        throw new Error("Bitte einen gültigen Raum-Code eingeben.");
      }
      this.destroyed = false;
      this.onStatusChange("connecting", "Verbinde mit Raum " + this.roomCode + "…");
      const PeerCtor = await loadPeerJs();

      return new Promise((resolve, reject) => {
        let settled = false;
        const peer = new PeerCtor({ config: ICE_CONFIG, debug: 0 });
        this.peer = peer;

        const fail = (msg) => {
          if (!settled) {
            settled = true;
            clearTimeout(openTimeout);
            try { peer.destroy(); } catch (_) {}
            reject(new Error(msg));
          }
        };

        const openTimeout = setTimeout(() => {
          fail(`Raum ${this.roomCode} antwortet nicht. Prüfe den Code oder ob der Host noch aktiv ist.`);
        }, 14000);

        peer.on("open", () => {
          this._openDataConnection(
            () => {
              clearTimeout(openTimeout);
              if (!settled) {
                settled = true;
                resolve();
              }
            },
            (errMsg) => {
              fail(errMsg);
            }
          );
        });

        peer.on("close", () => {
          if (!settled) {
            fail("WebRTC-Verbindung wurde vorzeitig geschlossen. Bitte erneut versuchen.");
          }
        });

        peer.on("error", (err) => {
          const type = err && err.type ? err.type : "";
          if (type === "peer-unavailable") {
            const msg = `Raum „${this.roomCode}“ wurde nicht gefunden. Bitte Code beim Host prüfen.`;
            this.onStatusChange("offline", msg);
            fail(msg);
            return;
          }
          if (!settled) {
            fail("WebRTC-Verbindung fehlgeschlagen (" + (type || "Netzwerkfehler") + ").");
          } else {
            this._scheduleReconnect(1500);
          }
        });
      });
    }

    _openDataConnection(onInitialOpen, onInitialFail) {
      if (this.destroyed || !this.peer || this.peer.destroyed) return;
      if (this.conn) {
        try { this.conn.close(); } catch (_) {}
        this.conn = null;
      }

      const conn = this.peer.connect(ROOM_PREFIX + this.roomCode, { reliable: true });
      this.conn = conn;

      conn.on("open", () => {
        this.reconnectAttempt = 0;
        this.onStatusChange("online", "Verbunden mit Raum " + this.roomCode);
        if (this.subscriber) this.subscriber.onStatus("online");
        const pid = (root.TuneLineClient && root.TuneLineClient.getPlayerId()) ||
          (this.subscriber && this.subscriber.playerId) || null;
        try { conn.send({ type: "hello", playerId: pid }); } catch (_) {}
        if (onInitialOpen) onInitialOpen();
      });

      conn.on("data", (msg) => {
        if (!msg || typeof msg !== "object") return;
        if (msg.type === "state" && msg.state) {
          this.lastState = msg.state;
          if (this.subscriber) {
            this.subscriber.onState(msg.state);
          }
          return;
        }
        if (msg.type === "rpc-res" && msg.reqId != null) {
          const p = this.pending.get(msg.reqId);
          if (!p) return;
          this.pending.delete(msg.reqId);
          clearTimeout(p.timer);
          if (msg.ok) p.resolve(msg.data || { ok: true });
          else p.reject(new Error(msg.error || "Aktion fehlgeschlagen"));
        }
      });

      conn.on("close", () => {
        this._rejectAllPending("Verbindung zum Host kurz unterbrochen…");
        if (this.subscriber) this.subscriber.onStatus("offline");
        this.onStatusChange("offline", "Verbindung unterbrochen – verbinde neu…");
        this._scheduleReconnect();
      });

      conn.on("error", () => {
        if (onInitialFail) onInitialFail("Datenkanal zum Host konnte nicht geöffnet werden.");
        this._scheduleReconnect();
      });
    }

    _scheduleReconnect(explicitDelayMs) {
      if (this.destroyed) return;
      if (this.reconnectTimer) return;
      this.reconnectAttempt++;
      const delay = explicitDelayMs != null ? explicitDelayMs : Math.min(8000, 1000 * this.reconnectAttempt);
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        if (this.destroyed) return;
        if (this.conn && this.conn.open) return;
        if (!this.peer || this.peer.destroyed) {
          this.connect().catch(() => {});
          return;
        }
        if (this.peer.disconnected) {
          try { this.peer.reconnect(); } catch (_) {}
        }
        this._openDataConnection();
      }, delay);
    }

    _rejectAllPending(reason) {
      for (const [id, p] of this.pending.entries()) {
        clearTimeout(p.timer);
        p.reject(new Error(reason));
        this.pending.delete(id);
      }
    }

    post(path, body) {
      return new Promise((resolve, reject) => {
        if (!this.conn || !this.conn.open) {
          reject(new Error("Nicht mit dem Host verbunden."));
          return;
        }
        const reqId = ++this.reqSeq;
        const timer = setTimeout(() => {
          this.pending.delete(reqId);
          reject(new Error("Host antwortet nicht (Zeitüberschreitung)."));
        }, 8000);
        this.pending.set(reqId, { resolve, reject, timer });
        try {
          this.conn.send({ type: "rpc", reqId, path, body: body || {} });
        } catch (err) {
          clearTimeout(timer);
          this.pending.delete(reqId);
          reject(err);
        }
      });
    }

    subscribe(playerId, onState, onStatus) {
      this.subscriber = { playerId: playerId || null, onState, onStatus };
      const isOpen = !!(this.conn && this.conn.open);
      onStatus(isOpen ? "online" : "offline");
      if (isOpen) {
        try { this.conn.send({ type: "hello", playerId: playerId || null }); } catch (_) {}
      }
      if (this.lastState) {
        queueMicrotask(() => {
          if (this.subscriber && this.lastState) this.subscriber.onState(this.lastState);
        });
      }
      return () => {
        this.subscriber = null;
      };
    }

    async fetchState() {
      return this.lastState;
    }

    disconnect() {
      this.destroyed = true;
      document.removeEventListener("visibilitychange", this.boundVisibility);
      if (this.reconnectTimer) {
        clearTimeout(this.reconnectTimer);
        this.reconnectTimer = null;
      }
      this._rejectAllPending("Raum verlassen.");
      if (this.conn) {
        try { this.conn.close(); } catch (_) {}
        this.conn = null;
      }
      if (this.peer) {
        try { this.peer.destroy(); } catch (_) {}
        this.peer = null;
      }
      this.subscriber = null;
    }
  }

  root.TuneLineWebRTC = {
    WebRtcHostServer,
    WebRtcPlayerTransport,
    generateRoomCode,
    normalizeRoomCode,
    loadPeerJs
  };
})(typeof window !== "undefined" ? window : globalThis);
