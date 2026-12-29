/**
 * TuneLine Static GitHub Pages UI Controller:
 * - Start Launcher ("Spiel hosten" vs "Raum beitreten" + auto-join via ?room=XXXXXX)
 * - Compact Host Control Dock (with fullscreen auto-collapse FAB)
 * - 3-Tab Host Drawer (Bühne / Playlists / Regeln) + QR Modal + Year Editor Modal
 * - Seamless Host-Plays-Too integration via Local Loopback Transport into the 1:1 Player UI!
 */
(function (root) {
  "use strict";

  const DECADES = [
    { key: 1940, label: "30er/40er" },
    { key: 1950, label: "50er" },
    { key: 1960, label: "60er" },
    { key: 1970, label: "70er" },
    { key: 1980, label: "80er" },
    { key: 1990, label: "90er" },
    { key: 2000, label: "2000er" },
    { key: 2010, label: "2010er" },
    { key: 2020, label: "2020er" }
  ];

  let role = "launcher"; // "launcher" | "host" | "player"
  let builtInDecks = [];
  let customDecks = [];
  let allDecks = [];
  let gameEngine = null;
  let audioController = null;
  let hostServer = null;
  let playerTransport = null;
  let hostStatus = { status: "idle", connectedPeers: 0, roomCode: null };
  let activeDrawerTab = "stage"; // "stage" | "playlists" | "settings"
  let activeImportTab = "deezer"; // "deezer" | "youtube" | "csv"
  let importState = { isImporting: false, processed: 0, total: 0, stage: "", error: null, success: null };
  let editingDeckId = null;
  let hostStartSeq = 0;
  let revealGuardUntilMs = 0;
  let lastHostRevealSig = "";
  let hostRevealGuardTimer = null;
  let lastDrawerRenderSig = "";
  let lastDrawerTabKey = "";
  let localLanInfo = { isLocalHostServer: false, localSignaling: false, preferredMode: "webrtc", lanBaseUrl: null, ips: [], port: null };
  let appConnectionMode = "webrtc"; // "webrtc" | "direct" (toggle shown ONLY inside Android app)
  let launcherBusy = false;
  let lastCancelAtMs = 0;
  let preloadDecksPromise = null;

  function el(tag, attrs = {}, children = []) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (k === "className") node.className = v;
      else if (k === "text") node.textContent = v;
      else if (k === "onclick") node.onclick = v;
      else if (k === "oninput") node.oninput = v;
      else if (k === "onchange") node.onchange = v;
      else if (k === "disabled") node.disabled = !!v;
      else if (k === "checked") node.checked = !!v;
      else if (k === "value") node.value = v;
      else if (k === "style") node.style.cssText = v;
      else if (v != null) node.setAttribute(k, String(v));
    }
    for (const child of children) {
      if (child == null) continue;
      if (typeof child === "string") node.appendChild(document.createTextNode(child));
      else node.appendChild(child);
    }
    return node;
  }

  function showToast(msg) {
    if (root.TuneLineClient && typeof root.TuneLineClient.showToast === "function") {
      root.TuneLineClient.showToast(msg);
    }
  }

  function isPrivateOrLocalHostname(hostname) {
    if (!hostname) return false;
    const h = String(hostname).toLowerCase();
    if (h === "localhost" || h === "127.0.0.1" || h === "::1" || h === "[::1]") return true;
    if (h.startsWith("192.168.") || h.startsWith("10.")) return true;
    const m172 = /^172\.(\d{1,3})\./.exec(h);
    if (m172) {
      const second = parseInt(m172[1], 10);
      if (second >= 16 && second <= 31) return true;
    }
    return false;
  }

  function hasNativeAndroidHostBridge() {
    return !!(root.TuneLineHost && typeof root.TuneLineHost.getLocalLanBaseUrl === "function");
  }

  function normalizeConnMode(raw) {
    return String(raw || "").toLowerCase() === "direct" ? "direct" : "webrtc";
  }

  function loadInitialAppConnectionMode() {
    if (hasNativeAndroidHostBridge() && typeof root.TuneLineHost.getConnectionMode === "function") {
      try {
        return normalizeConnMode(root.TuneLineHost.getConnectionMode());
      } catch (_) {}
    }
    try {
      return normalizeConnMode(localStorage.getItem("tuneline_app_conn_mode"));
    } catch (_) {
      return "webrtc";
    }
  }

  function setAppConnectionMode(mode) {
    const next = normalizeConnMode(mode);
    appConnectionMode = next;
    if (hasNativeAndroidHostBridge() && typeof root.TuneLineHost.setConnectionMode === "function") {
      try { root.TuneLineHost.setConnectionMode(next); } catch (_) {}
    }
    try { localStorage.setItem("tuneline_app_conn_mode", next); } catch (_) {}
    localLanInfo = Object.assign({}, localLanInfo, { preferredMode: next });

    if (launcherBusy) {
      cancelPendingConnection();
    } else if (role === "launcher") {
      renderLauncher();
    }
    showToast(
      next === "direct"
        ? "Direkte IP-Verbindung aktiviert (ohne WebRTC)"
        : "WebRTC-Verbindung aktiviert"
    );
  }

  function readNativeAndroidLanInfo() {
    if (!hasNativeAndroidHostBridge()) return null;
    try {
      const base = String(root.TuneLineHost.getLocalLanBaseUrl() || "").trim();
      const port = typeof root.TuneLineHost.getLocalServerPort === "function"
        ? Number(root.TuneLineHost.getLocalServerPort() || 0) || null
        : null;
      const mode = typeof root.TuneLineHost.getConnectionMode === "function"
        ? normalizeConnMode(root.TuneLineHost.getConnectionMode())
        : appConnectionMode;
      appConnectionMode = mode;
      return {
        isLocalHostServer: true,
        localSignaling: true,
        preferredMode: mode,
        lanBaseUrl: base || null,
        ips: [],
        port
      };
    } catch (_) {
      return { isLocalHostServer: true, localSignaling: true, preferredMode: appConnectionMode, lanBaseUrl: null, ips: [], port: null };
    }
  }

  function getActiveLocalConnectionMode() {
    if (hasNativeAndroidHostBridge()) return appConnectionMode;
    return normalizeConnMode(localLanInfo.preferredMode);
  }

  function updateLocalLanBannerInLauncher() {
    const banner = document.getElementById("tlLocalLanBanner");
    const badge = document.getElementById("tlLauncherModeBadge");
    if (badge) {
      if (localLanInfo.isLocalHostServer) {
        badge.textContent = getActiveLocalConnectionMode() === "direct"
          ? "📶 Lokales WLAN · Direkte IP"
          : "🏠 Lokales WLAN · WebRTC";
      } else {
        badge.textContent = "⚡ Peer-to-Peer WebRTC";
      }
    }
    if (!banner) return;
    if (!localLanInfo.isLocalHostServer) {
      banner.classList.add("hidden");
      banner.innerHTML = "";
      return;
    }
    banner.classList.remove("hidden");
    banner.classList.toggle("warning", !localLanInfo.lanBaseUrl);
    banner.innerHTML = "";
    const textSpan = el("span", {
      text: localLanInfo.lanBaseUrl
        ? `🏠 Lokaler WLAN-Server aktiv · ${localLanInfo.lanBaseUrl}`
        : "🏠 Lokaler Server aktiv · Bitte WLAN oder Hotspot einschalten, damit Freunde beitreten können."
    });
    const refreshBtn = el("button", {
      type: "button",
      className: "tl-btn tl-btn-soft tl-btn-sm",
      text: "↻ WLAN-IP",
      onclick: () => refreshLocalLanInfo(true)
    });
    banner.appendChild(textSpan);
    banner.appendChild(refreshBtn);
  }

  async function refreshLocalLanInfo(showFeedback = false) {
    let next = readNativeAndroidLanInfo() || {
      isLocalHostServer: localLanInfo.isLocalHostServer,
      localSignaling: localLanInfo.localSignaling,
      preferredMode: localLanInfo.preferredMode || "webrtc",
      lanBaseUrl: localLanInfo.lanBaseUrl,
      ips: localLanInfo.ips || [],
      port: localLanInfo.port || null
    };

    const shouldProbeEndpoint = !hasNativeAndroidHostBridge() && isPrivateOrLocalHostname(window.location.hostname);
    if (shouldProbeEndpoint && typeof fetch === "function") {
      let timer = null;
      try {
        const controller = typeof AbortController !== "undefined" ? new AbortController() : null;
        if (controller) timer = setTimeout(() => controller.abort(), 1500);
        const res = await fetch("./__tuneline_lan.json", {
          cache: "no-store",
          signal: controller ? controller.signal : undefined
        });
        if (res && res.ok) {
          const data = await res.json();
          if (data && data.isLocalHostServer) {
            next = {
              isLocalHostServer: true,
              localSignaling: !!(data.localSignaling || next.localSignaling),
              preferredMode: normalizeConnMode(data.preferredMode || next.preferredMode),
              lanBaseUrl: data.lanBaseUrl || next.lanBaseUrl || null,
              ips: Array.isArray(data.ips) ? data.ips : [],
              port: data.port || next.port || null
            };
          }
        }
      } catch (_) {
        // Static GitHub Pages or plain file server without __tuneline_lan.json -> silently ignore
      } finally {
        if (timer) clearTimeout(timer);
      }
    }

    localLanInfo = next;

    if (role === "launcher") {
      updateLocalLanBannerInLauncher();
    } else if (role === "host") {
      renderHostDrawerIfOpen();
      const qrBackdrop = document.getElementById("tlQrModalBackdrop");
      if (qrBackdrop && !qrBackdrop.classList.contains("hidden")) {
        openQrModal();
      }
    }

    if (showFeedback) {
      if (localLanInfo.lanBaseUrl) {
        showToast(`WLAN-Adresse aktiv: ${localLanInfo.lanBaseUrl}`);
      } else {
        showToast("Keine WLAN-/Hotspot-IP erkannt – bitte WLAN oder Hotspot einschalten.");
      }
    }
    return localLanInfo;
  }

  function buildInviteUrl(roomCode) {
    const mode = getActiveLocalConnectionMode();
    if (localLanInfo.lanBaseUrl) {
      try {
        const lanUrl = new URL(localLanInfo.lanBaseUrl);
        lanUrl.pathname = "/";
        lanUrl.searchParams.set("room", roomCode);
        if (mode === "direct") lanUrl.searchParams.set("mode", "direct");
        else lanUrl.searchParams.delete("mode");
        return lanUrl.toString();
      } catch (_) {}
    }
    const url = new URL(window.location.href);
    url.searchParams.set("room", roomCode);
    if (mode === "direct") url.searchParams.set("mode", "direct");
    else url.searchParams.delete("mode");
    return url.toString();
  }

  function syncFullscreenBodyClass() {
    const fs = !!(root.TuneLineClient && root.TuneLineClient.isFullscreen());
    document.body.classList.toggle("tl-in-fullscreen", fs);
  }

  function ensureShellDom() {
    const appShell = document.getElementById("app");
    if (!appShell) return;

    // 1. Compact Host Dock inserted at top of #app (before .topbar)
    if (!document.getElementById("tlHostDock")) {
      const dock = el("div", { id: "tlHostDock", className: "tl-host-dock hidden" });
      appShell.insertBefore(dock, appShell.firstChild);
    }

    // 2. Floating Host FAB (shown when Host is in fullscreen)
    if (!document.getElementById("tlHostFab")) {
      const fab = el("button", {
        id: "tlHostFab",
        type: "button",
        className: "tl-host-fab",
        text: "🎛 Host",
        onclick: () => openHostDrawer("stage")
      });
      document.body.appendChild(fab);
    }

    // 3. Discreet Room Chip in topbar for remote WebRTC players
    const topbarRight = document.querySelector(".topbar-right");
    if (topbarRight && !document.getElementById("tlPlayerRoomChip")) {
      const chip = el("button", {
        id: "tlPlayerRoomChip",
        type: "button",
        className: "tl-player-room-chip hidden",
        title: "Raum wechseln oder verlassen",
        onclick: () => leaveRoomToLauncher()
      });
      topbarRight.insertBefore(chip, topbarRight.firstChild);
    }

    // 4. Start Launcher Overlay (with delegated cancel button handler so taps always work on mobile WebView)
    if (!document.getElementById("tlStaticLauncher")) {
      const overlay = el("div", { id: "tlStaticLauncher", className: "tl-launcher-overlay" });
      const handleCancelDelegate = (e) => {
        const btn = e.target && e.target.closest && e.target.closest("[data-tl-cancel]");
        if (!btn) return;
        e.preventDefault();
        e.stopPropagation();
        const codeEl = document.getElementById("tlLauncherRoomInput");
        cancelPendingConnection(codeEl ? codeEl.value : "");
      };
      overlay.addEventListener("touchend", handleCancelDelegate, { passive: false });
      overlay.addEventListener("click", handleCancelDelegate);
      document.body.appendChild(overlay);
    }

    // 5. Host Drawer Modal
    if (!document.getElementById("tlHostDrawerBackdrop")) {
      const drawer = el("div", {
        id: "tlHostDrawerBackdrop",
        className: "tl-modal-backdrop hidden",
        onclick: (e) => { if (e.target.id === "tlHostDrawerBackdrop") closeHostDrawer(); }
      });
      document.body.appendChild(drawer);
    }

    // 6. QR Invite Quick Modal
    if (!document.getElementById("tlQrModalBackdrop")) {
      const qrModal = el("div", {
        id: "tlQrModalBackdrop",
        className: "tl-modal-backdrop hidden",
        onclick: (e) => { if (e.target.id === "tlQrModalBackdrop") closeQrModal(); }
      });
      document.body.appendChild(qrModal);
    }
  }

  function renderLauncher(prefillCode = "", statusMsg = "", isError = false, busy = false) {
    launcherBusy = !!busy;
    const overlay = document.getElementById("tlStaticLauncher");
    if (!overlay) return;
    overlay.classList.remove("hidden");
    overlay.innerHTML = "";

    const codeInput = el("input", {
      id: "tlLauncherRoomInput",
      type: "text",
      className: "tl-room-input",
      placeholder: "z. B. K7M4P9",
      maxlength: "12",
      autocomplete: "off",
      spellcheck: "false",
      value: prefillCode
    });

    const activeMode = getActiveLocalConnectionMode();
    const isDirect = localLanInfo.isLocalHostServer && activeMode === "direct";
    const isJoinDirect = !hasNativeAndroidHostBridge() && isDirect;

    const joinBtn = el("button", {
      type: "button",
      className: "tl-btn tl-btn-blue",
      disabled: busy,
      text: busy ? "Verbinde…" : (isJoinDirect ? "Per direkter IP beitreten" : "Per WebRTC beitreten"),
      onclick: () => joinAsWebRtcPlayer(codeInput.value)
    });

    codeInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter" && !busy) joinAsWebRtcPlayer(codeInput.value);
    });

    const hostBtn = el("button", {
      type: "button",
      className: "tl-btn tl-btn-coral",
      disabled: busy,
      text: busy ? "Starte Raum…" : "Neuen Raum hosten",
      onclick: () => startAsWebHost()
    });

    const statusTextSpan = el("span", { className: "tl-status-text", text: statusMsg || "" });
    const statusChildren = [statusTextSpan];
    if (busy) {
      const cancelBtn = el("button", {
        id: "tlCancelPendingBtn",
        type: "button",
        className: "tl-btn tl-btn-soft tl-btn-sm tl-cancel-btn",
        "data-tl-cancel": "1",
        text: "Abbrechen"
      });
      statusChildren.push(cancelBtn);
    }
    const statusBox = el("div", {
      className: "tl-launcher-status" + (statusMsg ? (isError ? " error" : "") : " hidden")
    }, statusChildren);

    const lanBanner = el("div", {
      id: "tlLocalLanBanner",
      className: "tl-lan-banner hidden"
    });

    // App-only connection mode toggle (WebRTC vs Direct IP) — hidden on GitHub Pages / PC browser
    const modeToggleSection = hasNativeAndroidHostBridge()
      ? el("div", { className: "tl-mode-switch-box" }, [
          el("div", { className: "tl-mode-switch-label", text: "Verbindungsmodus (nur in der App)" }),
          el("div", { className: "tl-mode-segmented" }, [
            el("button", {
              type: "button",
              className: "tl-mode-seg-btn" + (appConnectionMode === "webrtc" ? " active" : ""),
              text: "⚡ WebRTC",
              onclick: () => setAppConnectionMode("webrtc")
            }),
            el("button", {
              type: "button",
              className: "tl-mode-seg-btn" + (appConnectionMode === "direct" ? " active" : ""),
              text: "📶 Direkte IP",
              onclick: () => setAppConnectionMode("direct")
            })
          ]),
          el("div", {
            className: "tl-mode-switch-hint",
            text: appConnectionMode === "direct"
              ? "Freunde verbinden sich direkt über deine WLAN-IP – kein WebRTC/STUN nötig, ideal bei Hotspot- oder Router-Problemen."
              : "Peer-to-Peer WebRTC im WLAN mit automatischem Fallback auf die direkte IP-Verbindung."
          })
        ])
      : null;

    const cardChildren = [
      el("div", { className: "tl-launcher-header" }, [
        el("div", { className: "tl-launcher-brand" }, [
          el("img", {
            className: "tl-launcher-disc",
            src: "./static/tuneline-animated.svg",
            alt: "",
            "aria-hidden": "true",
            width: "48",
            height: "48"
          }),
          el("div", {}, [
            el("h1", { className: "tl-launcher-title", text: "TuneLine" }),
            el("p", {
              className: "tl-launcher-sub",
              text: isDirect
                ? "Das Musik-Zeitachsen-Partyspiel – direkt über deine WLAN-IP"
                : "Das Musik-Zeitachsen-Partyspiel – direkt im Browser per WebRTC"
            })
          ])
        ]),
        el("span", {
          id: "tlLauncherModeBadge",
          className: "tl-badge-webrtc",
          text: localLanInfo.isLocalHostServer
            ? (isDirect ? "📶 Lokales WLAN · Direkte IP" : "🏠 Lokales WLAN · WebRTC")
            : "⚡ Peer-to-Peer WebRTC"
        })
      ]),
      lanBanner
    ];
    if (modeToggleSection) cardChildren.push(modeToggleSection);
    cardChildren.push(statusBox);
    cardChildren.push(
      el("div", { className: "tl-launcher-grid" }, [
        el("div", { className: "tl-role-box host-role" }, [
          el("span", { className: "tl-role-tag", text: "🎙 Host + Mitspielen" }),
          el("h2", { text: "Spiel hosten" }),
          el("p", { text: "Erstellt sofort einen Raum-Code & QR-Code, spielt die 30-Sekunden-Hörproben aus allen 8 Decks (plus Deezer, YouTube Music & CSV) ab – und du kannst direkt am selben Gerät mitspielen." }),
          hostBtn
        ]),
        el("div", { className: "tl-role-box join-role" }, [
          el("span", { className: "tl-role-tag", text: "📱 Mitspieler" }),
          el("h2", { text: "Einem Raum beitreten" }),
          el("p", { text: "Gib den 6-stelligen Raum-Code vom Host ein oder scanne einfach den QR-Code – keine App und kein Login nötig." }),
          codeInput,
          joinBtn
        ])
      ])
    );

    overlay.appendChild(el("div", { className: "tl-launcher-card" }, cardChildren));
    updateLocalLanBannerInLauncher();
  }

  function hideLauncher() {
    const overlay = document.getElementById("tlStaticLauncher");
    if (overlay) overlay.classList.add("hidden");
  }

  function syncHostRevealGuard(st) {
    if (!st || st.phase !== "TURN_REVEALED") {
      if (hostRevealGuardTimer) {
        clearTimeout(hostRevealGuardTimer);
        hostRevealGuardTimer = null;
      }
      revealGuardUntilMs = 0;
      lastHostRevealSig = "";
      return;
    }
    const sig = st.battleReveal
      ? `B_${st.roundNumber}_${st.battleReveal.song.id}`
      : (st.reveal ? `C_${st.roundNumber}_${st.reveal.song.id}_${st.reveal.playerId}` : "");
    if (sig && sig !== lastHostRevealSig) {
      lastHostRevealSig = sig;
      revealGuardUntilMs = performance.now() + 1000;
      if (hostRevealGuardTimer) clearTimeout(hostRevealGuardTimer);
      hostRevealGuardTimer = setTimeout(() => {
        hostRevealGuardTimer = null;
        revealGuardUntilMs = 0;
        renderHostDrawerIfOpen();
      }, 1020);
    }
  }

  function cancelPendingConnection(prefillCode = "") {
    const now = Date.now();
    if (now - lastCancelAtMs < 250) return;
    lastCancelAtMs = now;
    hostStartSeq++;
    launcherBusy = false;
    role = "launcher";
    if (root.TuneLineWebRTC && typeof root.TuneLineWebRTC.abortAllActiveSignaling === "function") {
      try { root.TuneLineWebRTC.abortAllActiveSignaling(); } catch (_) {}
    }
    cleanupSession();
    renderLauncher(prefillCode, "Abgebrochen – du kannst es jederzeit erneut versuchen.", false, false);
  }

  function withHardTimeout(promise, ms, message) {
    let timer = null;
    const timeout = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error(message)), ms);
    });
    return Promise.race([promise, timeout]).finally(() => {
      if (timer) clearTimeout(timer);
    });
  }

  function setLauncherStatusText(msg) {
    const box = document.querySelector("#tlStaticLauncher .tl-launcher-status");
    if (!box) return;
    const span = box.querySelector(".tl-status-text");
    if (span) {
      span.textContent = msg;
    } else {
      const firstText = box.firstChild;
      if (firstText && firstText.nodeType === Node.TEXT_NODE) {
        firstText.textContent = msg;
      } else {
        box.insertBefore(document.createTextNode(msg), box.firstChild);
      }
    }
    box.classList.remove("hidden");
  }

  function ensureBuiltInDecksLoaded() {
    if (builtInDecks.length > 0) return Promise.resolve(builtInDecks);
    if (!preloadDecksPromise) {
      preloadDecksPromise = root.TuneLineImporter.loadBuiltInDecks()
        .then((decks) => {
          builtInDecks = decks;
          return decks;
        })
        .catch((err) => {
          preloadDecksPromise = null;
          throw err;
        });
    }
    return preloadDecksPromise;
  }

  async function startAsWebHost() {
    const startId = ++hostStartSeq;
    cleanupSession();
    try {
      renderLauncher("", "1/2 Lade Musik-Playlists…", false, true);

      await refreshLocalLanInfo(false);
      if (startId !== hostStartSeq) return;

      await ensureBuiltInDecksLoaded();
      if (startId !== hostStartSeq) return;

      customDecks = root.TuneLineImporter.loadCustomDecks();
      allDecks = builtInDecks.concat(customDecks);

      const savedSettings = root.TuneLineImporter.loadHostSettings();
      const savedDeckId = root.TuneLineImporter.loadSavedActiveDeckId();

      audioController = new root.TuneLineAudio.WebHostAudio({
        onAudioStarted: (songId) => {
          if (gameEngine) gameEngine.onAudioStartedPlaying(songId);
        },
        onStateChanged: () => {
          if (hostServer) hostServer.broadcastState();
          renderHostDock();
          renderHostDrawerIfOpen();
        }
      });
      audioController.unlockFromGesture();

      gameEngine = new root.TuneLineEngine.WebGameEngine({
        initialSettings: savedSettings || undefined,
        onTurnSongChanged: (song, autoPlay) => {
          if (song) {
            audioController.prepareAndPlay(song, gameEngine.state.settings.snippetDurationSec, autoPlay);
          } else {
            audioController.stop();
          }
        },
        onStateChanged: (nextState) => {
          syncHostRevealGuard(nextState);
          if (hostServer) hostServer.broadcastState();
          renderHostDock();
          renderHostDrawerIfOpen();
        },
        onSettingsChanged: (newSettings) => {
          root.TuneLineImporter.saveHostSettings(newSettings);
        }
      });

      const initialDeck = allDecks.find((d) => d.id === savedDeckId) || allDecks[0];
      if (initialDeck) {
        gameEngine.setActiveDeck(initialDeck);
      }

      const connMode = getActiveLocalConnectionMode();
      setLauncherStatusText(
        localLanInfo.localSignaling
          ? (connMode === "direct" ? "2/2 Starte direkten WLAN-IP-Raum…" : "2/2 Starte lokalen WebRTC-Raum…")
          : "2/2 Verbinde mit WebRTC-Server…"
      );

      hostServer = new root.TuneLineWebRTC.WebRtcHostServer(gameEngine, audioController, {
        useLocalSignaling: !!localLanInfo.localSignaling,
        connectionMode: connMode,
        onProgress: (msg) => {
          if (startId === hostStartSeq) {
            setLauncherStatusText("2/2 " + msg);
          }
        },
        onStatusChange: (st) => {
          hostStatus = st;
          renderHostDock();
          renderHostDrawerIfOpen();
        },
        onError: (err) => {
          if (role === "host") {
            showToast("Verbindungsfehler: " + (err && err.message ? err.message : "Verbindung prüfen"));
          }
        }
      });

      const roomCode = await withHardTimeout(
        hostServer.start(),
        8000,
        "Raumstart hat zu lange gedauert. Wechsle oben auf „Direkte IP“ oder versuche es erneut."
      );
      if (startId !== hostStartSeq || !roomCode) {
        cleanupSession();
        return;
      }

      role = "host";
      hideLauncher();

      // Update URL cleanly without reloading so accidental refresh keeps context visible
      try {
        const cleanUrl = new URL(window.location.href);
        cleanUrl.searchParams.delete("room");
        window.history.replaceState({}, "", cleanUrl.toString());
      } catch (_) {}

      const fab = document.getElementById("tlHostFab");
      if (fab) fab.classList.add("active-host");
      const chip = document.getElementById("tlPlayerRoomChip");
      if (chip) chip.classList.add("hidden");

      // Connect Host's own 1:1 Player UI via zero-latency Loopback Transport!
      root.TuneLineClient.setTransport(hostServer.createLocalLoopbackTransport());
      renderHostDock();
      showToast(`Raum ${roomCode} aktiv – QR-Code zum Einladen öffnen!`);
    } catch (err) {
      if (startId !== hostStartSeq) return;
      cleanupSession();
      renderLauncher("", err.message || "Raum konnte nicht gestartet werden.", true, false);
    }
  }

  async function joinAsWebRtcPlayer(rawCode, explicitMode = null) {
    const code = root.TuneLineWebRTC.normalizeRoomCode(rawCode);
    if (!code) {
      renderLauncher("", "Bitte gib zuerst den 6-stelligen Raum-Code vom Host ein.", true, false);
      return;
    }

    const joinId = ++hostStartSeq;
    cleanupSession();
    renderLauncher(code, `Verbinde mit Raum ${code}…`, false, true);

    await refreshLocalLanInfo(false);
    if (joinId !== hostStartSeq) return;

    const effectiveMode = explicitMode === "direct" ? "direct" : getActiveLocalConnectionMode();
    // Inside the Android host app, the embedded 127.0.0.1 server only holds rooms hosted by this device itself.
    // Joining another device's room by code must use PeerJS signaling rather than querying localhost.
    const useLocalSignaling = !hasNativeAndroidHostBridge() && !!localLanInfo.localSignaling;
    const transport = new root.TuneLineWebRTC.WebRtcPlayerTransport(code, {
      useLocalSignaling,
      connectionMode: effectiveMode,
      onStatusChange: (status, message) => {
        if (role === "player") {
          const chip = document.getElementById("tlPlayerRoomChip");
          if (chip) {
            chip.textContent = status === "online" ? `Raum ${code} ✕` : `⏳ ${code}…`;
          }
          if (status === "offline" && message) {
            showToast(message);
          }
        } else if (role === "launcher" && joinId === hostStartSeq && message) {
          setLauncherStatusText(message);
        }
      }
    });
    // Assign immediately so clicking "Abbrechen" cleanly aborts the in-flight connect()!
    playerTransport = transport;

    try {
      await transport.connect();
      if (joinId !== hostStartSeq) {
        try { transport.disconnect(); } catch (_) {}
        return;
      }
      role = "player";
      hideLauncher();

      const chip = document.getElementById("tlPlayerRoomChip");
      if (chip) {
        chip.textContent = `Raum ${code} ✕`;
        chip.classList.remove("hidden");
      }

      root.TuneLineClient.setTransport(transport);
      showToast(`Mit Raum ${code} verbunden!`);
    } catch (err) {
      try { transport.disconnect(); } catch (_) {}
      if (playerTransport === transport) playerTransport = null;
      if (joinId !== hostStartSeq) return;
      renderLauncher(code, (err && err.message) || `Verbindung zu Raum ${code} fehlgeschlagen.`, true, false);
    }
  }

  function cleanupSession() {
    if (audioController) {
      try { audioController.stop(); } catch (_) {}
      audioController = null;
    }
    if (hostServer) {
      try { hostServer.stop(); } catch (_) {}
      hostServer = null;
    }
    if (playerTransport) {
      try { playerTransport.disconnect(); } catch (_) {}
      playerTransport = null;
    }
    gameEngine = null;
    hostStatus = { status: "idle", connectedPeers: 0, roomCode: null };
    try { syncHostRevealGuard(null); } catch (_) {}
    if (root.TuneLineClient) {
      try { root.TuneLineClient.disconnectTransport(); } catch (_) {}
    }
    const dock = document.getElementById("tlHostDock");
    if (dock) dock.classList.add("hidden");
    const fab = document.getElementById("tlHostFab");
    if (fab) fab.classList.remove("active-host");
    const chip = document.getElementById("tlPlayerRoomChip");
    if (chip) chip.classList.add("hidden");
    closeHostDrawer();
    closeQrModal();
  }

  function leaveRoomToLauncher() {
    if (role === "host" && !window.confirm("Host-Raum wirklich schließen? Alle verbundenen Spieler werden getrennt.")) {
      return;
    }
    cleanupSession();
    role = "launcher";
    try {
      const cleanUrl = new URL(window.location.href);
      cleanUrl.searchParams.delete("room");
      window.history.replaceState({}, "", cleanUrl.toString());
    } catch (_) {}
    renderLauncher();
  }

  function fallbackCopyText(text) {
    try {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.setAttribute("readonly", "");
      ta.style.position = "fixed";
      ta.style.top = "-9999px";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.focus();
      ta.select();
      const copied = document.execCommand("copy");
      document.body.removeChild(ta);
      return !!copied;
    } catch (_) {
      return false;
    }
  }

  function copyInviteLink() {
    if (!hostStatus.roomCode) return;
    const link = buildInviteUrl(hostStatus.roomCode);
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText(link).then(
        () => showToast("Einladungslink kopiert!"),
        () => {
          if (fallbackCopyText(link)) showToast("Einladungslink kopiert!");
          else showToast("Raum-Code: " + hostStatus.roomCode);
        }
      );
    } else if (fallbackCopyText(link)) {
      showToast("Einladungslink kopiert!");
    } else {
      showToast("Raum-Code: " + hostStatus.roomCode);
    }
  }

  function renderHostDock() {
    const dock = document.getElementById("tlHostDock");
    if (!dock) return;
    if (role !== "host" || !gameEngine || !audioController) {
      dock.classList.add("hidden");
      return;
    }
    dock.classList.remove("hidden");
    dock.innerHTML = "";

    const st = gameEngine.state;
    const aud = audioController.state;
    const inTurn = st.phase === "TURN_ACTIVE" || st.phase === "TURN_REVEALED";

    const left = el("div", { className: "tl-host-dock-group" }, [
      el("span", { className: "tl-host-badge", text: "HOST" }),
      el("button", {
        type: "button",
        className: "tl-dock-pill code-pill",
        title: "QR-Code & Einladungslink anzeigen",
        text: `QR · ${hostStatus.roomCode || "…"}`,
        onclick: () => openQrModal()
      }),
      el("span", {
        className: "tl-dock-pill",
        text: `👥 ${st.players.length} (${hostStatus.connectedPeers} remote)`
      })
    ]);

    const rightItems = [];
    if (inTurn) {
      const playLabel = aud.autoplayBlocked
        ? "▶ Ton starten!"
        : (aud.status === "PLAYING" ? "⏸ Pause" : (aud.status === "LOADING" ? "⏳ Lädt…" : "▶ Play"));
      rightItems.push(el("button", {
        type: "button",
        className: "tl-dock-pill" + (aud.autoplayBlocked ? " alert-pill" : ""),
        text: playLabel,
        onclick: () => audioController.togglePlayPause()
      }));
      rightItems.push(el("button", {
        type: "button",
        className: "tl-dock-pill",
        title: "Hörprobe neu starten",
        text: "↻",
        onclick: () => audioController.replay()
      }));
      if (st.phase === "TURN_ACTIVE") {
        rightItems.push(el("button", {
          type: "button",
          className: "tl-dock-pill",
          title: "Anderen Song ziehen",
          text: "⏭ Skip",
          onclick: () => {
            audioController.unlockFromGesture();
            const res = gameEngine.skipCurrentSong("Song übersprungen – neuer Song gezogen!");
            if (!res.ok) showToast(res.error);
          }
        }));
      }
    }

    rightItems.push(el("button", {
      type: "button",
      className: "tl-dock-pill primary-pill",
      text: "🎛 Host-Menü",
      onclick: () => openHostDrawer(activeDrawerTab)
    }));

    dock.appendChild(left);
    dock.appendChild(el("div", { className: "tl-host-dock-group" }, rightItems));
  }

  function openQrModal() {
    const backdrop = document.getElementById("tlQrModalBackdrop");
    if (!backdrop || !hostStatus.roomCode) return;
    backdrop.classList.remove("hidden");
    backdrop.innerHTML = "";

    const inviteUrl = buildInviteUrl(hostStatus.roomCode);
    const qrWrap = el("div", { className: "tl-qr-box" });
    qrWrap.innerHTML = root.TuneLineQR.renderQrSvg(inviteUrl, 230);

    const lanHint = localLanInfo.isLocalHostServer
      ? el("div", {
          className: "tl-lan-inline-note" + (localLanInfo.lanBaseUrl ? "" : " warning"),
          text: localLanInfo.lanBaseUrl
            ? "🏠 Lokaler WLAN-Server aktiv – Freunde im selben WLAN oder Hotspot scannen einfach diesen QR-Code."
            : "⚠️ Kein WLAN/Hotspot erkannt – QR zeigt aktuell localhost. Verbinde dich mit WLAN/Hotspot und tippe „↻ WLAN-IP“."
        })
      : null;

    const modalActions = [
      el("button", {
        type: "button",
        className: "tl-btn tl-btn-blue",
        style: "flex:1;",
        text: "🔗 Link kopieren",
        onclick: copyInviteLink
      })
    ];
    if (localLanInfo.isLocalHostServer) {
      modalActions.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-outline",
        text: "↻ WLAN-IP",
        onclick: () => refreshLocalLanInfo(true)
      }));
    }
    modalActions.push(el("button", {
      type: "button",
      className: "tl-btn tl-btn-soft",
      text: "Schließen",
      onclick: closeQrModal
    }));

    const sheet = el("div", { className: "tl-drawer-sheet", style: "max-width:440px" }, [
      el("div", { className: "tl-drawer-header" }, [
        el("h2", { text: localLanInfo.isLocalHostServer ? "📱 Lokal im WLAN einladen" : "📱 Spieler einladen (WebRTC)" }),
        el("button", { type: "button", className: "icon-close", text: "✕", onclick: closeQrModal })
      ]),
      el("div", { className: "tl-drawer-body", style: "align-items:center;text-align:center;" }, [
        lanHint,
        qrWrap,
        el("div", { className: "tl-big-code", text: hostStatus.roomCode }),
        el("p", {
          style: "margin:0;font-size:0.84rem;color:#5B627A;word-break:break-all;",
          text: inviteUrl
        }),
        el("div", { style: "display:flex;gap:8px;width:100%;flex-wrap:wrap;" }, modalActions)
      ])
    ]);
    backdrop.appendChild(sheet);
  }

  function closeQrModal() {
    const backdrop = document.getElementById("tlQrModalBackdrop");
    if (backdrop) backdrop.classList.add("hidden");
  }

  function openHostDrawer(tab) {
    if (tab) activeDrawerTab = tab;
    const backdrop = document.getElementById("tlHostDrawerBackdrop");
    if (!backdrop) return;
    backdrop.classList.remove("hidden");
    lastDrawerRenderSig = "";
    renderHostDrawer();
  }

  function closeHostDrawer() {
    editingDeckId = null;
    lastDrawerRenderSig = "";
    lastDrawerTabKey = "";
    const backdrop = document.getElementById("tlHostDrawerBackdrop");
    if (backdrop) backdrop.classList.add("hidden");
  }

  function computeHostDrawerSignature() {
    if (!gameEngine || !audioController) return "";
    const st = gameEngine.state;
    const aud = audioController.state;
    const base = `${hostStatus.roomCode || ""}|${activeDrawerTab}|${editingDeckId || ""}|${localLanInfo.isLocalHostServer ? 1 : 0}|${localLanInfo.lanBaseUrl || ""}`;
    if (activeDrawerTab === "stage") {
      const playersSig = st.players.map((p) => `${p.id}:${p.timeline.length}:${p.bonusPoints}`).join(",");
      const guardLocked = st.phase === "TURN_REVEALED" && performance.now() < revealGuardUntilMs ? "1" : "0";
      return `${base}|${st.phase}|${st.settings.gameMode}|${st.activeDeckId}|${st.remainingSongsInDeck}|${aud.status}|${aud.autoplayBlocked ? 1 : 0}|${guardLocked}|${playersSig}`;
    }
    if (activeDrawerTab === "playlists") {
      const impSig = `${importState.isImporting ? 1 : 0}:${importState.processed}:${importState.total}:${importState.stage}:${importState.error || ""}:${importState.success || ""}`;
      const decksSig = allDecks.map((d) => `${d.id}:${d.songs.length}`).join(",");
      return `${base}|${st.activeDeckId}|${activeImportTab}|${impSig}|${decksSig}`;
    }
    // Settings tab: ignore timer ticks & audio ticks completely!
    return `${base}|${st.totalSongsInDeck}|${JSON.stringify(st.settings)}`;
  }

  function renderHostDrawerIfOpen() {
    const backdrop = document.getElementById("tlHostDrawerBackdrop");
    if (!backdrop || backdrop.classList.contains("hidden")) return;
    const nextSig = computeHostDrawerSignature();
    if (nextSig === lastDrawerRenderSig) return;
    // Never yank focus away while user is typing a playlist URL / CSV or editing a year
    const activeEl = document.activeElement;
    if (
      activeEl &&
      backdrop.contains(activeEl) &&
      (activeEl.tagName === "INPUT" || activeEl.tagName === "TEXTAREA") &&
      !importState.isImporting
    ) {
      return;
    }
    renderHostDrawer();
  }

  function renderHostDrawer() {
    const backdrop = document.getElementById("tlHostDrawerBackdrop");
    if (!backdrop || !gameEngine) return;

    const currentTabKey = `${activeDrawerTab}|${editingDeckId || ""}`;
    const prevBody = backdrop.querySelector(".tl-drawer-body");
    const prevScrollTop = (prevBody && currentTabKey === lastDrawerTabKey) ? prevBody.scrollTop : 0;

    lastDrawerRenderSig = computeHostDrawerSignature();
    lastDrawerTabKey = currentTabKey;
    backdrop.innerHTML = "";

    const tabs = el("div", { className: "tl-drawer-tabs" }, [
      el("button", {
        type: "button",
        className: "tl-tab-btn" + (activeDrawerTab === "stage" ? " active" : ""),
        text: "🎙 Bühne",
        onclick: () => { editingDeckId = null; activeDrawerTab = "stage"; renderHostDrawer(); }
      }),
      el("button", {
        type: "button",
        className: "tl-tab-btn" + (activeDrawerTab === "playlists" ? " active" : ""),
        text: "🎵 Playlists",
        onclick: () => { activeDrawerTab = "playlists"; renderHostDrawer(); }
      }),
      el("button", {
        type: "button",
        className: "tl-tab-btn" + (activeDrawerTab === "settings" ? " active" : ""),
        text: "⚙️ Regeln",
        onclick: () => { editingDeckId = null; activeDrawerTab = "settings"; renderHostDrawer(); }
      })
    ]);

    const body = el("div", { className: "tl-drawer-body" });
    if (activeDrawerTab === "stage") renderStageTab(body);
    else if (activeDrawerTab === "playlists") renderPlaylistsTab(body);
    else renderSettingsTab(body);

    const sheet = el("div", { className: "tl-drawer-sheet" }, [
      el("div", { className: "tl-drawer-header" }, [
        el("h2", { text: `TuneLine Host · Raum ${hostStatus.roomCode || "…"}` }),
        el("button", { type: "button", className: "icon-close", text: "✕", onclick: closeHostDrawer })
      ]),
      tabs,
      body
    ]);
    backdrop.appendChild(sheet);

    if (prevScrollTop > 0) {
      body.scrollTop = prevScrollTop;
    }
  }

  function renderStageTab(container) {
    const st = gameEngine.state;
    const aud = audioController.state;
    const inviteUrl = hostStatus.roomCode ? buildInviteUrl(hostStatus.roomCode) : "";

    // Card 1: Room Code + QR
    const qrBox = el("div", { className: "tl-qr-box" });
    if (inviteUrl) qrBox.innerHTML = root.TuneLineQR.renderQrSvg(inviteUrl, 136);

    const inviteButtons = [
      el("button", { type: "button", className: "tl-btn tl-btn-blue tl-btn-sm", text: "🔗 Link kopieren", onclick: copyInviteLink }),
      el("button", { type: "button", className: "tl-btn tl-btn-outline tl-btn-sm", text: "🔍 Großer QR", onclick: openQrModal })
    ];
    if (localLanInfo.isLocalHostServer) {
      inviteButtons.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-soft tl-btn-sm",
        text: "↻ WLAN-IP",
        onclick: () => refreshLocalLanInfo(true)
      }));
    }

    const stageLanNote = localLanInfo.isLocalHostServer
      ? el("div", {
          className: "tl-lan-inline-note" + (localLanInfo.lanBaseUrl ? "" : " warning"),
          text: localLanInfo.lanBaseUrl
            ? `🏠 Lokaler WLAN-Server: ${localLanInfo.lanBaseUrl}`
            : "⚠️ Kein WLAN/Hotspot erkannt – verbinde dich und tippe „↻ WLAN-IP“."
        })
      : null;

    container.appendChild(el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: "Einladen per QR-Code oder Raum-Code" }),
      stageLanNote,
      el("div", { className: "tl-qr-layout" }, [
        qrBox,
        el("div", { style: "flex:1;min-width:190px;display:flex;flex-direction:column;gap:8px;" }, [
          el("div", { className: "tl-big-code", text: hostStatus.roomCode || "…" }),
          el("div", {
            style: "font-size:0.82rem;color:#5B627A;",
            text: `Aktives Deck: ${st.activeDeckName} (${st.remainingSongsInDeck} Songs)`
          }),
          el("div", { style: "display:flex;gap:8px;flex-wrap:wrap;" }, inviteButtons)
        ])
      ])
    ]));

    // Card 2: Mode Switch & Match Controls (Mode switch ONLY when no game is active!)
    const canSwitch = st.phase === "LOBBY" || st.phase === "GAME_OVER";
    const actionBtns = [];
    if (st.phase === "LOBBY") {
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-coral",
        style: "flex:1;",
        text: "▶ Spiel starten",
        onclick: () => {
          audioController.unlockFromGesture();
          const res = gameEngine.startGame();
          if (!res.ok) showToast(res.error);
          else closeHostDrawer();
        }
      }));
    } else if (st.phase === "TURN_ACTIVE") {
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-blue tl-btn-sm",
        text: aud.status === "PLAYING" ? "⏸ Pause" : "▶ Hörprobe abspielen",
        onclick: () => audioController.togglePlayPause()
      }));
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-soft tl-btn-sm",
        text: "↻ Wiederholen",
        onclick: () => audioController.replay()
      }));
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-outline tl-btn-sm",
        text: "⏭ Anderer Song",
        onclick: () => {
          audioController.unlockFromGesture();
          const res = gameEngine.skipCurrentSong("Song übersprungen!");
          if (!res.ok) showToast(res.error);
        }
      }));
    } else if (st.phase === "TURN_REVEALED") {
      const guardLocked = performance.now() < revealGuardUntilMs;
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-coral",
        style: "flex:1;",
        disabled: guardLocked,
        text: "▶ Nächster Zug",
        onclick: () => {
          if (performance.now() < revealGuardUntilMs) return;
          audioController.unlockFromGesture();
          const res = gameEngine.nextTurn(null);
          if (!res.ok) showToast(res.error);
          else closeHostDrawer();
        }
      }));
    } else if (st.phase === "GAME_OVER") {
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-coral",
        style: "flex:1;",
        text: "▶ Direkt neue Partie",
        onclick: () => {
          audioController.unlockFromGesture();
          const res = gameEngine.restartGame();
          if (!res.ok) showToast(res.error);
          else closeHostDrawer();
        }
      }));
    }

    if (st.phase !== "LOBBY") {
      actionBtns.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-soft tl-btn-sm",
        text: "Zur Lobby",
        onclick: () => gameEngine.returnToLobby()
      }));
    }

    container.appendChild(el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: "Spielmodus & Steuerung" }),
      el("div", { className: "tl-chip-row" }, [
        el("button", {
          type: "button",
          className: "tl-chip" + (st.settings.gameMode === "CLASSIC" ? " active" : ""),
          disabled: !canSwitch,
          text: "🎲 Klassisch",
          onclick: () => { const r = gameEngine.setGameMode("CLASSIC"); if (!r.ok) showToast(r.error); }
        }),
        el("button", {
          type: "button",
          className: "tl-chip" + (st.settings.gameMode === "BATTLE" ? " active" : ""),
          disabled: !canSwitch,
          text: "⚔️ Battle (gleichzeitig)",
          onclick: () => { const r = gameEngine.setGameMode("BATTLE"); if (!r.ok) showToast(r.error); }
        })
      ]),
      el("div", { style: "display:flex;gap:8px;flex-wrap:wrap;" }, actionBtns)
    ]));

    // Card 3: Connected Players
    const playerRows = st.players.length === 0
      ? [el("p", { style: "margin:0;font-size:0.84rem;color:#5B627A;", text: "Noch keine Spieler beigetreten. Du kannst direkt im Hintergrund deinen Namen eingeben und mitspielen!" })]
      : st.players.map((p) => el("div", { className: "tl-player-row" }, [
          el("div", { style: "display:flex;align-items:center;gap:8px;" }, [
            el("span", { text: p.avatarEmoji }),
            el("strong", { text: p.name }),
            el("span", { style: "font-size:0.78rem;color:#5B627A;", text: `${p.timeline.length} Karten · ${p.bonusPoints} Bonus` })
          ]),
          el("button", {
            type: "button",
            className: "tl-btn tl-btn-danger tl-btn-sm",
            text: "Entfernen",
            onclick: () => gameEngine.removePlayer(p.id)
          })
        ]));

    container.appendChild(el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: `Spieler im Raum (${st.players.length})` }),
      ...playerRows
    ]));

    container.appendChild(el("button", {
      type: "button",
      className: "tl-btn tl-btn-danger",
      text: "Host-Raum beenden & Startseite öffnen",
      onclick: leaveRoomToLauncher
    }));
  }

  function renderPlaylistsTab(container) {
    // Sub-view: Song Year Editor for a custom deck
    if (editingDeckId) {
      const deck = allDecks.find((d) => d.id === editingDeckId);
      if (deck) {
        container.appendChild(el("div", { style: "display:flex;align-items:center;justify-content:space-between;gap:8px;" }, [
          el("h3", { className: "tl-section-title", text: `Jahre prüfen: ${deck.name} (${deck.songs.length})` }),
          el("button", {
            type: "button",
            className: "tl-btn tl-btn-soft tl-btn-sm",
            text: "← Zurück",
            onclick: () => { editingDeckId = null; renderHostDrawer(); }
          })
        ]));
        deck.songs.slice(0, 200).forEach((s) => {
          const inp = el("input", {
            type: "number",
            min: "1930",
            max: "2026",
            className: "tl-year-input",
            value: String(s.year),
            onchange: (e) => {
              const y = parseInt(e.target.value, 10);
              if (y >= 1930 && y <= 2026) {
                customDecks = root.TuneLineImporter.updateCustomSongYear(deck.id, s.id, y);
                allDecks = builtInDecks.concat(customDecks);
                if (gameEngine.state.activeDeckId === deck.id) {
                  const updated = allDecks.find((d) => d.id === deck.id);
                  if (updated) gameEngine.setActiveDeck(updated);
                }
                showToast(`Jahr auf ${y} gespeichert`);
              }
            }
          });
          container.appendChild(el("div", { className: "tl-year-row" }, [
            el("div", { style: "flex:1;min-width:0;" }, [
              el("div", { className: "tl-deck-name", text: s.title }),
              el("div", { className: "tl-deck-sub", text: s.artist })
            ]),
            inp
          ]));
        });
        return;
      }
      editingDeckId = null;
    }

    // Importer Card (Deezer Link + YouTube Music + CSV/Text)
    const importCard = el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: "Eigene Playlist importieren (Deezer, YouTube Music oder CSV / Text)" }),
      el("div", { className: "tl-chip-row" }, [
        el("button", {
          type: "button",
          className: "tl-chip" + (activeImportTab === "deezer" ? " active" : ""),
          disabled: importState.isImporting,
          text: "🟣 Deezer-Link",
          onclick: () => { activeImportTab = "deezer"; renderHostDrawer(); }
        }),
        el("button", {
          type: "button",
          className: "tl-chip" + (activeImportTab === "youtube" ? " active" : ""),
          disabled: importState.isImporting,
          text: "🔴 YouTube Music",
          onclick: () => { activeImportTab = "youtube"; renderHostDrawer(); }
        }),
        el("button", {
          type: "button",
          className: "tl-chip" + (activeImportTab === "csv" ? " active" : ""),
          disabled: importState.isImporting,
          text: "📄 CSV / Text (bis 500)",
          onclick: () => { activeImportTab = "csv"; renderHostDrawer(); }
        })
      ])
    ]);

    if (activeImportTab === "deezer") {
      const urlInput = el("input", {
        type: "url",
        className: "tl-field",
        placeholder: "https://www.deezer.com/de/playlist/...",
        disabled: importState.isImporting
      });
      const goBtn = el("button", {
        type: "button",
        className: "tl-btn tl-btn-blue",
        disabled: importState.isImporting,
        text: importState.isImporting ? "Importiere…" : "Deezer-Playlist importieren",
        onclick: async () => {
          const val = urlInput.value.trim();
          if (!val) { showToast("Bitte Deezer-Link einfügen"); return; }
          await runWebImport(() => root.TuneLineImporter.importDeezerPlaylist(val, builtInDecks, onImportProgress));
        }
      });
      importCard.appendChild(urlInput);
      importCard.appendChild(goBtn);
    } else if (activeImportTab === "youtube") {
      const urlInput = el("input", {
        type: "url",
        className: "tl-field",
        placeholder: "https://music.youtube.com/playlist?list=...",
        disabled: importState.isImporting
      });
      const hint = el("div", {
        style: "font-size:0.78rem;color:#5B627A;line-height:1.35;",
        text: "Öffentliche oder nicht gelistete YouTube-Music- / YouTube-Playlists (bis 500 Songs). Ermittelt automatisch die Erstveröffentlichung & 30s-Hörproben."
      });
      const goBtn = el("button", {
        type: "button",
        className: "tl-btn tl-btn-coral",
        disabled: importState.isImporting,
        text: importState.isImporting ? "Importiere…" : "YouTube-Music-Playlist importieren",
        onclick: async () => {
          const val = urlInput.value.trim();
          if (!val) { showToast("Bitte YouTube-Music-Playlist-Link einfügen"); return; }
          await runWebImport(() => root.TuneLineImporter.importYoutubeMusicPlaylist(val, builtInDecks, onImportProgress));
        }
      });
      importCard.appendChild(urlInput);
      importCard.appendChild(hint);
      importCard.appendChild(goBtn);
    } else {
      const nameInput = el("input", {
        type: "text",
        className: "tl-field",
        placeholder: "Name der Playlist (optional)",
        disabled: importState.isImporting
      });
      const textArea = el("textarea", {
        className: "tl-field tl-textarea",
        placeholder: "Exportify-CSV einfügen oder Zeilen im Format:\nQueen - Bohemian Rhapsody\nPrince - Purple Rain (1984)",
        disabled: importState.isImporting
      });
      const countLabel = el("div", { style: "font-size:0.8rem;font-weight:700;color:#047857;", text: "" });
      const updateCount = () => {
        const txt = textArea.value;
        if (!txt.trim()) { countLabel.textContent = ""; return; }
        const n = root.TuneLineImporter.parseCsvOrText(txt).tracks.length;
        countLabel.textContent = n > 0 ? `✓ ${n} Songs erkannt (max. 500)` : "Keine gültigen Zeilen erkannt";
        countLabel.style.color = n > 0 ? "#047857" : "#991B1B";
      };
      textArea.oninput = updateCount;

      const fileInput = el("input", {
        type: "file",
        accept: ".csv,.txt,text/csv,text/plain",
        style: "display:none",
        onchange: (e) => {
          const file = e.target.files && e.target.files[0];
          if (!file) return;
          if (file.size > 2 * 1024 * 1024) {
            showToast("Datei zu groß (max. 2 MB)");
            return;
          }
          const reader = new FileReader();
          reader.onload = () => {
            textArea.value = String(reader.result || "");
            if (!nameInput.value.trim()) {
              nameInput.value = file.name.replace(/\.(csv|txt)$/i, "").replace(/_/g, " ");
            }
            updateCount();
          };
          reader.readAsText(file, "UTF-8");
        }
      });

      const pickBtn = el("button", {
        type: "button",
        className: "tl-btn tl-btn-outline tl-btn-sm",
        disabled: importState.isImporting,
        text: "📂 CSV- oder TXT-Datei wählen",
        onclick: () => fileInput.click()
      });
      const goBtn = el("button", {
        type: "button",
        className: "tl-btn tl-btn-blue",
        disabled: importState.isImporting,
        text: importState.isImporting ? "Importiere…" : "CSV / Text importieren",
        onclick: async () => {
          if (!textArea.value.trim()) { showToast("Bitte CSV oder Titelliste einfügen"); return; }
          await runWebImport(() =>
            root.TuneLineImporter.importCsvOrTextPlaylist(textArea.value, nameInput.value.trim(), builtInDecks, onImportProgress)
          );
        }
      });

      importCard.appendChild(fileInput);
      importCard.appendChild(pickBtn);
      importCard.appendChild(nameInput);
      importCard.appendChild(textArea);
      importCard.appendChild(countLabel);
      importCard.appendChild(goBtn);
    }

    if (importState.isImporting) {
      const pct = importState.total > 0 ? Math.round((importState.processed / importState.total) * 100) : 20;
      importCard.appendChild(el("div", { className: "tl-progress-track" }, [
        el("div", { className: "tl-progress-fill", style: `width:${pct}%` })
      ]));
      importCard.appendChild(el("div", { style: "font-size:0.8rem;color:#5B627A;", text: importState.stage }));
    }
    if (importState.error) {
      importCard.appendChild(el("div", { className: "tl-launcher-status error", text: importState.error }));
    }
    if (importState.success && !importState.isImporting) {
      importCard.appendChild(el("div", {
        style: "padding:8px 12px;border-radius:10px;background:#DDF7EC;color:#047857;font-size:0.82rem;font-weight:700;",
        text: `✓ Importiert: ${importState.success}`
      }));
    }
    container.appendChild(importCard);

    // Custom Decks Section
    if (customDecks.length > 0) {
      const customWrap = el("div", { className: "tl-deck-list" });
      customDecks.forEach((d) => customWrap.appendChild(buildDeckItem(d, true)));
      container.appendChild(el("h3", { className: "tl-section-title", text: "Deine importierten Playlists" }));
      container.appendChild(customWrap);
    }

    // Built-in 8 Decks Section
    const builtInWrap = el("div", { className: "tl-deck-list" });
    builtInDecks.forEach((d) => builtInWrap.appendChild(buildDeckItem(d, false)));
    container.appendChild(el("h3", { className: "tl-section-title", text: `Eingebaute Playlists (${builtInDecks.length})` }));
    container.appendChild(builtInWrap);
  }

  function buildDeckItem(deck, isCustom) {
    const selected = gameEngine.state.activeDeckId === deck.id;
    const actions = [];
    if (isCustom) {
      actions.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-outline tl-btn-sm",
        text: "Jahre",
        onclick: (e) => {
          e.stopPropagation();
          editingDeckId = deck.id;
          renderHostDrawer();
        }
      }));
      actions.push(el("button", {
        type: "button",
        className: "tl-btn tl-btn-danger tl-btn-sm",
        text: "✕",
        onclick: (e) => {
          e.stopPropagation();
          customDecks = root.TuneLineImporter.deleteCustomDeck(deck.id);
          allDecks = builtInDecks.concat(customDecks);
          if (gameEngine.state.activeDeckId === deck.id && builtInDecks[0]) {
            selectDeck(builtInDecks[0]);
          }
          renderHostDrawer();
        }
      }));
    }
    if (selected) {
      actions.unshift(el("span", { style: "font-size:0.76rem;font-weight:800;color:#FF4D6D;", text: "✓ Aktiv" }));
    }

    return el("div", {
      className: "tl-deck-item" + (selected ? " selected" : ""),
      onclick: () => selectDeck(deck)
    }, [
      el("span", { className: "tl-deck-dot", style: `background:${deck.accentHex || "#FF4D6D"}` }),
      el("div", { className: "tl-deck-meta" }, [
        el("div", { className: "tl-deck-name", text: deck.name }),
        el("div", { className: "tl-deck-sub", text: `${deck.songs.length} Songs · ${deck.subtitle || ""}` })
      ]),
      el("div", { style: "display:flex;align-items:center;gap:6px;" }, actions)
    ]);
  }

  function selectDeck(deck) {
    gameEngine.setActiveDeck(deck);
    root.TuneLineImporter.saveActiveDeckId(deck.id);
    showToast(`Playlist gewählt: ${deck.name}`);
    renderHostDrawer();
  }

  function onImportProgress(p) {
    importState = Object.assign({}, importState, {
      isImporting: true,
      processed: p.processed || 0,
      total: p.total || 0,
      stage: p.stage || ""
    });
    renderHostDrawerIfOpen();
  }

  async function runWebImport(fn) {
    importState = { isImporting: true, processed: 0, total: 0, stage: "Starte Import…", error: null, success: null };
    renderHostDrawer();
    try {
      const deck = await fn();
      customDecks = root.TuneLineImporter.loadCustomDecks();
      allDecks = builtInDecks.concat(customDecks);
      selectDeck(deck);
      importState = { isImporting: false, processed: deck.songs.length, total: deck.songs.length, stage: "", error: null, success: deck.name };
    } catch (err) {
      importState = { isImporting: false, processed: 0, total: 0, stage: "", error: err.message || "Import fehlgeschlagen.", success: null };
    }
    renderHostDrawer();
  }

  function renderSettingsTab(container) {
    const s = gameEngine.state.settings;

    const makeChoiceRow = (title, options, currentVal, onSelect) => {
      return el("div", { className: "tl-section-card" }, [
        el("h3", { className: "tl-section-title", text: title }),
        el("div", { className: "tl-chip-row" }, options.map((opt) =>
          el("button", {
            type: "button",
            className: "tl-chip" + (currentVal === opt.value ? " active" : ""),
            text: opt.label,
            onclick: () => { onSelect(opt.value); renderHostDrawer(); }
          })
        ))
      ]);
    };

    container.appendChild(makeChoiceRow(
      "Zielkarten zum Gewinnen",
      [5, 7, 10, 12, 15].map((v) => ({ value: v, label: `${v} Karten` })),
      s.targetCards,
      (v) => gameEngine.updateSettings({ targetCards: v })
    ));

    container.appendChild(makeChoiceRow(
      "Zug-Timer (startet ab Hörprobe)",
      [
        { value: 0, label: "Kein Limit" },
        { value: 20, label: "20 s" },
        { value: 30, label: "30 s" },
        { value: 45, label: "45 s" },
        { value: 60, label: "60 s" },
        { value: 90, label: "90 s" }
      ],
      s.turnDurationSec,
      (v) => gameEngine.updateSettings({ turnDurationSec: v })
    ));

    container.appendChild(makeChoiceRow(
      "Hörproben-Länge",
      [15, 20, 25, 30].map((v) => ({ value: v, label: `${v} s` })),
      s.snippetDurationSec,
      (v) => gameEngine.updateSettings({ snippetDurationSec: v })
    ));

    // Decade Filter
    const selectedSet = new Set(s.selectedDecades || []);
    container.appendChild(el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: `Jahrzehnte-Filter (${gameEngine.state.totalSongsInDeck} passende Songs)` }),
      el("div", { className: "tl-chip-row" }, [
        el("button", {
          type: "button",
          className: "tl-chip" + (selectedSet.size === 0 ? " active" : ""),
          text: "Alle",
          onclick: () => { gameEngine.updateSettings({ selectedDecades: [] }); renderHostDrawer(); }
        }),
        ...DECADES.map((d) => el("button", {
          type: "button",
          className: "tl-chip" + (selectedSet.has(d.key) ? " active" : ""),
          text: d.label,
          onclick: () => {
            const next = new Set(selectedSet);
            if (next.has(d.key)) next.delete(d.key);
            else next.add(d.key);
            gameEngine.updateSettings({ selectedDecades: Array.from(next) });
            renderHostDrawer();
          }
        }))
      ])
    ]));

    // Boolean Toggles
    const makeToggle = (label, checked, onChange) => el("label", { className: "tl-toggle-row" }, [
      el("span", { text: label }),
      el("input", { type: "checkbox", checked, onchange: (e) => onChange(e.target.checked) })
    ]);

    container.appendChild(el("div", { className: "tl-section-card" }, [
      el("h3", { className: "tl-section-title", text: "Weitere Optionen" }),
      makeToggle(
        "Spieler dürfen Extrapunkte & Moduswechsel bestätigen",
        s.allowActivePlayerBonusCheck,
        (val) => gameEngine.updateSettings({ allowActivePlayerBonusCheck: val })
      ),
      makeToggle(
        "Hörprobe automatisch bei Zugbeginn starten",
        s.autoPlayOnTurnStart,
        (val) => gameEngine.updateSettings({ autoPlayOnTurnStart: val })
      )
    ]));
  }

  function init() {
    appConnectionMode = loadInitialAppConnectionMode();
    ensureShellDom();
    document.addEventListener("fullscreenchange", syncFullscreenBodyClass);
    document.addEventListener("webkitfullscreenchange", syncFullscreenBodyClass);
    // Also observe body ios-focus-mode class changes
    const obs = new MutationObserver(syncFullscreenBodyClass);
    obs.observe(document.body, { attributes: true, attributeFilter: ["class"] });

    // Release PeerJS signaling sockets cleanly on mobile page unload / bfcache transitions
    window.addEventListener("pagehide", () => {
      hostStartSeq++;
      cleanupSession();
      role = "launcher";
    });
    window.addEventListener("pageshow", (ev) => {
      if (ev && ev.persisted && role === "launcher") {
        cleanupSession();
        renderLauncher();
      }
    });

    // Check URL ?room=XXXXXX (& optional ?mode=direct) for instant QR-Code join!
    const params = new URLSearchParams(window.location.search);
    const roomParam = params.get("room");
    const modeParam = params.get("mode");
    if (roomParam && root.TuneLineWebRTC.normalizeRoomCode(roomParam)) {
      joinAsWebRtcPlayer(roomParam, modeParam);
    } else {
      renderLauncher();
      refreshLocalLanInfo(false);
      // Warm up built-in playlists in background so starting a room is instant
      ensureBuiltInDecksLoaded().catch(() => {});
    }
  }

  root.TuneLineStaticApp = {
    init,
    startAsWebHost,
    joinAsWebRtcPlayer,
    leaveRoomToLauncher,
    refreshLocalLanInfo,
    setAppConnectionMode
  };
})(typeof window !== "undefined" ? window : globalThis);
