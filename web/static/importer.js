/**
 * TuneLine Web Playlist Repository & Importer (Static GitHub Pages).
 * Supports:
 * - Loading all 9 built-in decks from ./decks/manifest.json
 * - Deezer public playlist links (via CORS-free Deezer JSONP, paginated up to 500 tracks)
 * - CSV (Exportify, Soundiiz, TuneMyMusic) & plain-text lists ("Artist - Title (Year)", up to 500)
 * - Automatic Original Release Year correction (Anti-Best-Of + 0ms built-in catalog lookup)
 * - localStorage persistence for custom decks, year edits, and host settings
 */
(function (root) {
  "use strict";

  const MAX_IMPORT_SONGS = 500;
  const CUSTOM_DECKS_KEY = "tuneline_web_custom_decks_v1";
  const HOST_SETTINGS_KEY = "tuneline_web_host_settings_v1";
  const ACTIVE_DECK_KEY = "tuneline_web_active_deck_id_v1";

  const TITLE_HEADERS = new Set([
    "trackname", "track", "title", "song", "songname", "name", "titel", "lied"
  ]);
  const ARTIST_HEADERS = new Set([
    "artistnames", "artistname", "artist", "artists", "interpret", "künstler", "kuenstler", "band"
  ]);
  const ALBUM_HEADERS = new Set(["albumname", "album"]);
  const YEAR_HEADERS = new Set([
    "releasedate", "albumreleasedate", "year", "jahr", "releaseyear", "erscheinungsjahr", "date"
  ]);

  const COMPILATION_KEYWORDS = [
    "greatest hits", "best of", "the very best", "essential", "anthology",
    "collection", "collected", "gold", "platinum", "ultimate", "definitive",
    "complete", "bravo hits", "fetenhits", "kuschelrock", "now that's what i call",
    "now thats what i call", "club rotation", "future trance", "kontor",
    "top of the pops", "mega hits", "megahits", "chart hits", "superhits",
    "100 hits", "50 hits", "hits of the", "best songs", "classics", "klassiker",
    "remaster", "remastered", "anniversary", "deluxe", "reissue", "soundtrack",
    "party hits", "oldies", "memories", "legende", "legenden", "singles", "hitsingles",
    "compilation", "various", "box set", "modern era", "number ones", "motion picture",
    "inspired by", "live at", "live in", "tribute", "karaoke", "lullaby", "renditions",
    "cover", "covers", "acoustic", "unplugged", "symphonic", "philharmonic", "orchestra",
    "piano", "instrumental", "history", "original album"
  ];
  const YEAR_RANGE_COMP_RE = /\b(19\d{2}|20\d{2})\s*[-–—]\s*(19\d{2}|20\d{2})\b/;

  function extractYearFromDateString(raw) {
    if (!raw) return null;
    const m = String(raw).match(/(19[2-9][0-9]|20[0-2][0-9])/);
    return m ? parseInt(m[1], 10) : null;
  }

  function delayMs(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  async function fetchWithTimeout(url, options = {}, timeoutMs = 10000, fetchFn = null) {
    const fn = fetchFn || (typeof fetch === "function" ? fetch : null);
    if (!fn) throw new Error("Fetch API nicht verfügbar.");
    if (typeof AbortController === "undefined") {
      return fn(url, options);
    }
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), timeoutMs);
    try {
      return await fn(url, Object.assign({}, options, { signal: ctrl.signal }));
    } finally {
      clearTimeout(timer);
    }
  }

  function extractDeezerPlaylistId(rawInput) {
    const trimmed = String(rawInput || "").trim();
    if (!trimmed) return null;
    const m1 = trimmed.match(/deezer\.com\/(?:[a-z]{2}\/)?playlist\/(\d+)/i);
    if (m1) return m1[1];
    const m2 = trimmed.match(/\/playlist\/(\d+)/i);
    if (m2) return m2[1];
    if (/^\d{5,15}$/.test(trimmed)) return trimmed;
    return null;
  }

  function extractYoutubePlaylistId(rawInput) {
    const trimmed = String(rawInput || "").trim();
    if (!trimmed) return null;
    const listParam = trimmed.match(/[?&]list=([A-Za-z0-9_-]{8,120})/i);
    if (listParam) return listParam[1];
    if (/^(?:PL|OLAK5uy_|RDCLAK5uy_|UU|LL|FL|VL)[A-Za-z0-9_-]{6,120}$/.test(trimmed)) {
      return trimmed.startsWith("VL") ? trimmed.slice(2) : trimmed;
    }
    return null;
  }

  function cleanBaseTitle(raw) {
    return String(raw || "")
      .replace(/\s*[-–—]\s*(?:remaster(?:ed)?|radio edit|single version|album version|original mix|mono|stereo|\d{4}\s*remaster).*$/i, "")
      .replace(/\s*[(\[](?:[^)\]]*(?:remaster|edit|version|edition|feat\.?|ft\.?|official|audio|video|lyric|lyrics|remix|live|mix|anniversary|deluxe|hd|4k|visualizer)[^)\]]*)[)\]]/gi, "")
      .replace(/\s+/g, " ")
      .trim();
  }

  function cleanYoutubeTrack(rawTitle, rawArtist) {
    const rawT = String(rawTitle || "").trim();
    let title = cleanBaseTitle(rawT) || rawT;
    let artist = String(rawArtist || "")
      .replace(/\s*-\s*Topic$/i, "")
      .replace(/\s*Official(?:\s+Artist)?(?:\s+Channel)?$/i, "")
      .replace(/VEVO$/i, "")
      .trim();

    const normSimple = (s) => String(s || "").toLowerCase().replace(/[^a-z0-9]/g, "");
    const isLabelChannel = /\b(?:records|music|tv|channel|lyrics|sounds|media|entertainment|rhino|sony|warner|universal|atlantic|recordings|hits|audio|video)\b/i.test(artist);

    for (const sep of [" - ", " – ", " — "]) {
      const idx = title.indexOf(sep);
      if (idx > 0 && idx + sep.length < title.length) {
        const left = title.slice(0, idx).trim();
        const right = title.slice(idx + sep.length).trim();
        const leftNorm = normSimple(left);
        const artistNorm = normSimple(artist);
        const artistMatchesLeft = !!(
          leftNorm &&
          artistNorm &&
          (leftNorm === artistNorm || artistNorm.includes(leftNorm) || leftNorm.includes(artistNorm))
        );
        if (!artist || artist.toLowerCase() === "unbekannt" || artistMatchesLeft || isLabelChannel) {
          artist = left;
          title = cleanBaseTitle(right) || right;
        }
        break;
      }
    }

    const cleanedTitle = cleanBaseTitle(title) || title;
    return {
      title: cleanedTitle,
      artist: artist || "Unbekannt"
    };
  }

  function primaryArtistName(raw) {
    return String(raw || "")
      .split(/\s*(?:,|;|feat\.?|ft\.?|&| x )\s*/i)[0]
      .trim();
  }

  function normalizeTrackKey(artist, title) {
    const norm = (s) => String(s || "")
      .toLowerCase()
      .normalize("NFD")
      .replace(/[\u0300-\u036f]/g, "")
      .replace(/[^a-z0-9]/g, "");
    return `${norm(primaryArtistName(artist))}::${norm(cleanBaseTitle(title))}`;
  }

  function isLikelyCompilationOrRemaster(albumTitle, trackTitle) {
    const combined = `${albumTitle || ""} ${trackTitle || ""}`.toLowerCase();
    if (YEAR_RANGE_COMP_RE.test(combined)) return true;
    return COMPILATION_KEYWORDS.some((kw) => combined.includes(kw));
  }

  function normalizeHeader(raw) {
    return String(raw || "")
      .toLowerCase()
      .replace("\uFEFF", "")
      .replace(/[^a-z0-9äöüß]/g, "");
  }

  function parseAllCsvRows(content, delimiter) {
    const rows = [];
    let currentRow = [];
    let field = "";
    let inQuotes = false;
    for (let i = 0; i < content.length; i++) {
      const ch = content[i];
      if (inQuotes) {
        if (ch === '"') {
          if (i + 1 < content.length && content[i + 1] === '"') {
            field += '"';
            i++;
          } else {
            inQuotes = false;
          }
        } else {
          field += ch;
        }
      } else if (ch === '"') {
        inQuotes = true;
      } else if (ch === delimiter) {
        currentRow.push(field);
        field = "";
      } else if (ch === "\n") {
        currentRow.push(field);
        field = "";
        if (currentRow.some((c) => c.trim().length > 0)) rows.push(currentRow);
        currentRow = [];
      } else {
        field += ch;
      }
    }
    if (field.length > 0 || currentRow.length > 0) {
      currentRow.push(field);
      if (currentRow.some((c) => c.trim().length > 0)) rows.push(currentRow);
    }
    return rows;
  }

  function detectCsvDelimiter(headerLine) {
    const candidates = [",", ";", "\t"];
    let best = null;
    let bestCount = 0;
    for (const ch of candidates) {
      const count = headerLine.split(ch).length - 1;
      if (count > bestCount) {
        bestCount = count;
        best = ch;
      }
    }
    return bestCount >= 1 ? best : null;
  }

  function parseCsvOrText(rawContent, fallbackName = "Eigene Playlist") {
    const cleaned = String(rawContent || "").replace(/^\uFEFF/, "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const nonEmptyLines = cleaned.split("\n").map((l) => l.trim()).filter(Boolean);
    const titleFallback = String(fallbackName || "").trim() || "Eigene Playlist";
    if (nonEmptyLines.length === 0) {
      return { playlistTitle: titleFallback, tracks: [] };
    }

    const firstLine = nonEmptyLines[0];
    const delimiter = detectCsvDelimiter(firstLine);
    let parsed = [];

    if (delimiter) {
      const headerCols = (parseAllCsvRows(firstLine, delimiter)[0] || []).map(normalizeHeader);
      const titleCol = headerCols.findIndex((c) => TITLE_HEADERS.has(c));
      const artistCol = headerCols.findIndex((c) => ARTIST_HEADERS.has(c));
      if (titleCol >= 0 && artistCol >= 0) {
        const albumCol = headerCols.findIndex((c) => ALBUM_HEADERS.has(c));
        const yearCol = headerCols.findIndex((c) => YEAR_HEADERS.has(c));
        const rows = parseAllCsvRows(cleaned, delimiter);
        for (let i = 1; i < rows.length; i++) {
          const row = rows[i];
          const title = (row[titleCol] || "").trim();
          const rawArtist = (row[artistCol] || "").trim();
          if (!title) continue;
          const artist = rawArtist.replace(/\s*;\s*/g, ", ").trim() || "Unbekannt";
          const album = albumCol >= 0 ? (row[albumCol] || "").trim() : "";
          const year = yearCol >= 0 ? extractYearFromDateString(row[yearCol]) : null;
          parsed.push({ title, artist, album, sourceYear: year });
        }
      }
    }

    if (parsed.length === 0) {
      const separators = [" - ", " – ", " — ", " | ", "\t"];
      for (const rawLine of nonEmptyLines) {
        let line = rawLine.replace(/^\s*(?:\d+[.)]|[-•*])\s+/, "").trim();
        if (!line) continue;
        let explicitYear = null;
        const ym = line.match(/\s*[(\[](19[3-9][0-9]|20[0-1][0-9]|202[0-9])[)\]]\s*$/);
        if (ym) {
          explicitYear = parseInt(ym[1], 10);
          line = line.slice(0, ym.index).trim();
        }
        let artist = "";
        let title = "";
        for (const sep of separators) {
          const idx = line.indexOf(sep);
          if (idx > 0 && idx + sep.length < line.length) {
            artist = line.slice(0, idx).trim();
            title = line.slice(idx + sep.length).trim();
            break;
          }
        }
        if (!title && line.includes(",")) {
          const parts = line.split(",");
          if (parts[0].trim() && parts.slice(1).join(",").trim()) {
            artist = parts[0].trim();
            title = parts.slice(1).join(",").trim();
          }
        }
        if (!title) {
          title = line;
          artist = "Unbekannt";
        }
        parsed.push({ title, artist: artist || "Unbekannt", album: "", sourceYear: explicitYear });
      }
    }

    const seen = new Set();
    const unique = [];
    for (const t of parsed) {
      const key = `${t.artist.toLowerCase()}::${t.title.toLowerCase()}`;
      if (t.title && !seen.has(key)) {
        seen.add(key);
        unique.push(t);
        if (unique.length >= MAX_IMPORT_SONGS) break;
      }
    }
    return { playlistTitle: titleFallback, tracks: unique };
  }

  function buildLocalCatalogIndex(decks) {
    const map = new Map();
    for (const deck of decks || []) {
      if (deck.source && deck.source !== "BUILT_IN") continue;
      for (const song of deck.songs || []) {
        const key = normalizeTrackKey(song.artist, song.title);
        const existing = map.get(key);
        if (!existing || song.year < existing.year) {
          map.set(key, song);
        }
      }
    }
    return map;
  }

  async function loadBuiltInDecks() {
    const res = await fetchWithTimeout("./decks/manifest.json", { cache: "no-cache" }, 10000);
    if (!res.ok) throw new Error("Konnte Playlist-Katalog nicht laden.");
    const manifest = await res.json();

    const loaded = await Promise.all(
      manifest.map(async (entry) => {
        const dRes = await fetchWithTimeout(`./${entry.file}`, { cache: "force-cache" }, 10000);
        if (!dRes.ok) return null;
        const arr = await dRes.json();
        const songs = arr.map((obj, idx) => ({
          id: `${entry.id}_${idx}`,
          title: obj.t,
          artist: obj.a,
          year: Number(obj.y),
          previewUrl: obj.p || null,
          deezerTrackId: obj.d ? Number(obj.d) : null,
          itunesTrackId: obj.i ? Number(obj.i) : null
        }));
        return {
          id: entry.id,
          name: entry.name,
          subtitle: entry.subtitle,
          accentHex: entry.accentHex,
          badgeIcon: entry.badgeIcon,
          source: "BUILT_IN",
          songs
        };
      })
    );
    return loaded.filter(Boolean);
  }

  function loadCustomDecks() {
    try {
      const raw = localStorage.getItem(CUSTOM_DECKS_KEY);
      if (!raw) return [];
      const arr = JSON.parse(raw);
      return Array.isArray(arr) ? arr : [];
    } catch (_) {
      return [];
    }
  }

  function saveCustomDeck(deck) {
    const list = loadCustomDecks().filter((d) => d.id !== deck.id);
    list.unshift(deck);
    try {
      localStorage.setItem(CUSTOM_DECKS_KEY, JSON.stringify(list));
    } catch (_) {}
    return list;
  }

  function deleteCustomDeck(deckId) {
    const list = loadCustomDecks().filter((d) => d.id !== deckId);
    try {
      localStorage.setItem(CUSTOM_DECKS_KEY, JSON.stringify(list));
    } catch (_) {}
    return list;
  }

  function updateCustomSongYear(deckId, songId, newYear) {
    const clamped = Math.max(1930, Math.min(2026, Number(newYear) || 2000));
    const list = loadCustomDecks().map((d) => {
      if (d.id !== deckId) return d;
      return Object.assign({}, d, {
        songs: (d.songs || []).map((s) => (s.id === songId ? Object.assign({}, s, { year: clamped }) : s))
      });
    });
    try {
      localStorage.setItem(CUSTOM_DECKS_KEY, JSON.stringify(list));
    } catch (_) {}
    return list;
  }

  function loadHostSettings() {
    try {
      const raw = localStorage.getItem(HOST_SETTINGS_KEY);
      return raw ? JSON.parse(raw) : null;
    } catch (_) {
      return null;
    }
  }

  function saveHostSettings(settings) {
    try {
      localStorage.setItem(HOST_SETTINGS_KEY, JSON.stringify(settings));
    } catch (_) {}
  }

  function loadSavedActiveDeckId() {
    try { return localStorage.getItem(ACTIVE_DECK_KEY) || "deck_alltime"; } catch (_) { return "deck_alltime"; }
  }

  function saveActiveDeckId(id) {
    try { localStorage.setItem(ACTIVE_DECK_KEY, id); } catch (_) {}
  }

  async function fetchDeezerJsonpWithRetry(fetchJsonp, url, rateState) {
    if (!fetchJsonp) return null;
    const minSpacingMs = rateState && typeof rateState.deezerSpacingMs === "number"
      ? rateState.deezerSpacingMs
      : 115;

    for (let attempt = 0; attempt < 3; attempt++) {
      if (rateState && minSpacingMs > 0) {
        const elapsed = Date.now() - (rateState.lastDeezerMs || 0);
        if (elapsed < minSpacingMs) {
          await delayMs(minSpacingMs - elapsed);
        }
        rateState.lastDeezerMs = Date.now();
      }
      try {
        const data = await fetchJsonp(url);
        if (data && data.error && Number(data.error.code) === 4) {
          // Deezer quota limit exceeded (50 req / 5s) -> back off and retry cleanly
          await delayMs(1300 * (attempt + 1));
          continue;
        }
        return data;
      } catch (_) {
        if (attempt < 2) {
          await delayMs(450 * (attempt + 1));
        }
      }
    }
    return null;
  }

  async function lookupDeezerAlbumYear(albumId, fetchJsonp, albumYearCache, rateState) {
    if (!albumId || !fetchJsonp) return null;
    if (albumYearCache.has(albumId)) {
      return albumYearCache.get(albumId);
    }
    const albumData = await fetchDeezerJsonpWithRetry(
      fetchJsonp,
      `https://api.deezer.com/album/${encodeURIComponent(albumId)}?output=jsonp`,
      rateState
    );
    const y = albumData ? extractYearFromDateString(albumData.release_date) : null;
    const validYear = (y && y >= 1920 && y <= 2029) ? y : null;
    albumYearCache.set(albumId, validYear);
    return validYear;
  }

  async function queryItunesSearch(term, limit, fetchJsonp, fetchFn, rateState) {
    if (rateState && rateState.itunesCooldownUntil && Date.now() < rateState.itunesCooldownUntil) {
      return [];
    }
    const url = `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&media=music&entity=song&limit=${limit}`;
    const fn = fetchFn || (typeof fetch === "function" ? fetch : null);
    let fetchFailed = false;
    if (fn) {
      try {
        const res = await fetchWithTimeout(url, { cache: "no-store" }, 7000, fn);
        if (res.status === 403 || res.status === 429) {
          if (rateState) {
            rateState.itunesCooldownUntil = Date.now() + 30000;
            rateState.itunesConsecutiveFailures = (rateState.itunesConsecutiveFailures || 0) + 1;
          }
          return [];
        }
        if (res.ok) {
          const data = await res.json();
          if (rateState) rateState.itunesConsecutiveFailures = 0;
          if (data && Array.isArray(data.results)) return data.results;
        }
      } catch (_) {
        fetchFailed = true;
        // Fall through to JSONP fallback when CORS fetch is blocked or rate-limited without CORS headers
      }
    }
    if (!fetchJsonp) {
      if (fetchFailed && rateState) {
        rateState.itunesConsecutiveFailures = (rateState.itunesConsecutiveFailures || 0) + 1;
        if (rateState.itunesConsecutiveFailures >= 2) {
          rateState.itunesCooldownUntil = Date.now() + 30000;
        }
      }
      return [];
    }
    try {
      const data = await fetchJsonp(url);
      if (rateState) rateState.itunesConsecutiveFailures = 0;
      return (data && Array.isArray(data.results)) ? data.results : [];
    } catch (_) {
      if (rateState) {
        rateState.itunesConsecutiveFailures = (rateState.itunesConsecutiveFailures || 0) + 1;
        if (rateState.itunesConsecutiveFailures >= 2) {
          rateState.itunesCooldownUntil = Date.now() + 30000;
        }
      }
      return [];
    }
  }

  async function findItunesTrackMeta(title, artist, fetchJsonp, fetchFn, rateState) {
    const baseTitle = cleanBaseTitle(title);
    const primaryArtist = primaryArtistName(artist);
    const term = `${primaryArtist === "Unbekannt" ? "" : primaryArtist} ${baseTitle}`.trim();
    if (!term) return null;

    const items = await queryItunesSearch(term, 25, fetchJsonp, fetchFn, rateState);
    if (!items.length) return null;

    const expectedKey = normalizeTrackKey(primaryArtist, baseTitle);
    const expectedArtistNorm = expectedKey.split("::")[0];
    let earliestOriginal = null;
    let earliestAny = null;
    let bestPreviewItem = null;
    let fallbackArtistMatch = null;

    for (const item of items) {
      if (!item) continue;
      const key = normalizeTrackKey(item.artistName, item.trackName);
      const isExact = key === expectedKey;
      const artistNorm = key.split("::")[0];
      const sameArtist = expectedArtistNorm && artistNorm === expectedArtistNorm;
      const isComp = isLikelyCompilationOrRemaster(item.collectionName, item.trackName);

      if (isExact && item.previewUrl) {
        if (!bestPreviewItem || (!isComp && isLikelyCompilationOrRemaster(bestPreviewItem.collectionName, bestPreviewItem.trackName))) {
          bestPreviewItem = item;
        }
      }
      if (!fallbackArtistMatch && sameArtist && item.previewUrl) {
        fallbackArtistMatch = item;
      }

      const y = extractYearFromDateString(item.releaseDate);
      if (!y || y < 1920 || y > 2029) continue;

      if (isExact) {
        if (!earliestAny || y < earliestAny) earliestAny = y;
        if (!isComp) {
          if (!earliestOriginal || y < earliestOriginal) earliestOriginal = y;
        }
      }
    }

    if (!bestPreviewItem) {
      bestPreviewItem = fallbackArtistMatch || items.find((it) => it && it.previewUrl) || items[0];
    }
    // Only trust a non-exact fallback year if artist matches cleanly (never a cover/tribute year)
    const fallbackYear = fallbackArtistMatch ? extractYearFromDateString(fallbackArtistMatch.releaseDate) : null;

    return {
      year: earliestOriginal || earliestAny || fallbackYear || null,
      hasOriginalMatch: !!earliestOriginal,
      itunesTrackId: bestPreviewItem && bestPreviewItem.trackId ? Number(bestPreviewItem.trackId) : null,
      previewUrl: bestPreviewItem && bestPreviewItem.previewUrl ? bestPreviewItem.previewUrl : null,
      albumTitle: bestPreviewItem && bestPreviewItem.collectionName ? bestPreviewItem.collectionName : ""
    };
  }

  async function findEarliestDeezerOriginalMeta(title, artist, fetchJsonp, albumYearCache, rateState) {
    if (!fetchJsonp) return null;
    const baseTitle = cleanBaseTitle(title);
    const primaryArtist = primaryArtistName(artist);
    if (!baseTitle) return null;

    const q = primaryArtist && primaryArtist !== "Unbekannt"
      ? `artist:"${primaryArtist}" track:"${baseTitle}"`
      : baseTitle;
    const data = await fetchDeezerJsonpWithRetry(
      fetchJsonp,
      `https://api.deezer.com/search?q=${encodeURIComponent(q)}&limit=15&output=jsonp`,
      rateState
    );
    const items = (data && Array.isArray(data.data)) ? data.data : [];
    if (!items.length) return null;

    const expectedKey = normalizeTrackKey(primaryArtist, baseTitle);
    const originalAlbumIds = [];
    const fallbackAlbumIds = [];
    const seenAlbums = new Set();
    let bestTrackId = null;

    for (const item of items) {
      if (!item) continue;
      const key = normalizeTrackKey(item.artist && item.artist.name, item.title || item.title_short);
      const isExact = primaryArtist === "Unbekannt" || key === expectedKey;
      if (!isExact) continue;

      const isComp = isLikelyCompilationOrRemaster(item.album && item.album.title, item.title);
      if (item.id && (!bestTrackId || !isComp)) {
        if (!bestTrackId) bestTrackId = Number(item.id);
      }

      if (item.album && item.album.id) {
        const aid = Number(item.album.id);
        if (!seenAlbums.has(aid)) {
          seenAlbums.add(aid);
          if (!isComp) originalAlbumIds.push(aid);
          else fallbackAlbumIds.push(aid);
        }
      }
    }

    if (!bestTrackId && items[0] && items[0].id) {
      bestTrackId = Number(items[0].id);
    }

    // Prefer earliest release year across non-compilation studio albums first
    let earliest = null;
    const toCheck = originalAlbumIds.length > 0 ? originalAlbumIds.slice(0, 5) : fallbackAlbumIds.slice(0, 3);
    for (const aid of toCheck) {
      const y = await lookupDeezerAlbumYear(aid, fetchJsonp, albumYearCache, rateState);
      if (y && (!earliest || y < earliest)) {
        earliest = y;
      }
    }
    return {
      year: earliest,
      deezerTrackId: bestTrackId
    };
  }

  async function enrichCandidates(candidates, builtInDecks, deckPrefix, onProgress, deps = {}) {
    const localIndex = buildLocalCatalogIndex(builtInDecks);
    const fetchJsonp = deps.fetchJsonp || (root.TuneLineAudio && root.TuneLineAudio.fetchJsonp) || null;
    const fetchFn = deps.fetchFn || (typeof fetch === "function" ? fetch : null);
    const albumYearCache = new Map();
    const rateState = {
      lastDeezerMs: 0,
      deezerSpacingMs: typeof deps.deezerSpacingMs === "number" ? deps.deezerSpacingMs : 115,
      itunesCooldownUntil: 0
    };
    const songs = [];
    const total = candidates.length;

    for (let i = 0; i < total; i++) {
      const c = candidates[i];
      if (onProgress) {
        onProgress({ processed: i, total, stage: `Prüfe Erstveröffentlichung & Hörproben (${i + 1}/${total})…` });
      }

      const key = normalizeTrackKey(c.artist, c.title);
      const localMatch = localIndex.get(key);
      if (localMatch) {
        songs.push({
          id: `${deckPrefix}_${i}`,
          title: cleanBaseTitle(c.title) || localMatch.title,
          artist: c.artist !== "Unbekannt" ? c.artist : localMatch.artist,
          year: localMatch.year,
          deezerTrackId: localMatch.deezerTrackId || c.deezerTrackId || null,
          itunesTrackId: localMatch.itunesTrackId || null,
          previewUrl: localMatch.previewUrl || null
        });
        continue;
      }

      let year = c.sourceYear || null;
      let deezerTrackId = c.deezerTrackId || null;
      let deezerAlbumId = c.deezerAlbumId || null;
      let itunesTrackId = null;
      let previewUrl = null;
      let albumTitle = c.album || "";

      // Stage 1: Resolve release_date directly from Deezer /track/{id} and /album/{id}
      if (deezerTrackId && fetchJsonp) {
        if (!year && deezerAlbumId && albumYearCache.has(deezerAlbumId)) {
          const cachedAlbumYear = albumYearCache.get(deezerAlbumId);
          if (cachedAlbumYear) year = cachedAlbumYear;
        }
        if (!year) {
          const trackData = await fetchDeezerJsonpWithRetry(
            fetchJsonp,
            `https://api.deezer.com/track/${encodeURIComponent(deezerTrackId)}?output=jsonp`,
            rateState
          );
          if (trackData && !trackData.error) {
            const tYear = extractYearFromDateString(trackData.release_date);
            const aYear = extractYearFromDateString(trackData.album && trackData.album.release_date);
            const resolved = (tYear && aYear) ? Math.min(tYear, aYear) : (tYear || aYear);
            if (resolved) year = resolved;
            if (trackData.album) {
              if (!albumTitle && trackData.album.title) albumTitle = trackData.album.title;
              if (!deezerAlbumId && trackData.album.id) deezerAlbumId = Number(trackData.album.id);
              if (deezerAlbumId && aYear) {
                albumYearCache.set(deezerAlbumId, aYear);
              }
            }
          }
        }
        if (!year && deezerAlbumId) {
          const aYear = await lookupDeezerAlbumYear(deezerAlbumId, fetchJsonp, albumYearCache, rateState);
          if (aYear) year = aYear;
        }
      }

      const suspectComp = isLikelyCompilationOrRemaster(albumTitle, c.title);

      // Stage 2: ALWAYS search iTunes (limit=25) to find the true earliest original release year
      // (catches reissues/remasters/compilations even without obvious album title keywords!)
      const itunesMeta = await findItunesTrackMeta(c.title, c.artist, fetchJsonp, fetchFn, rateState);
      if (itunesMeta) {
        if (!deezerTrackId && itunesMeta.itunesTrackId) itunesTrackId = itunesMeta.itunesTrackId;
        if (!deezerTrackId && itunesMeta.previewUrl) previewUrl = itunesMeta.previewUrl;
        if (!albumTitle && itunesMeta.albumTitle) albumTitle = itunesMeta.albumTitle;
        if (itunesMeta.year && (!year || itunesMeta.year < year || (suspectComp && itunesMeta.hasOriginalMatch))) {
          year = itunesMeta.year;
        }
      }

      // Stage 3: Deezer Search for earliest non-compilation album year + audio fallback when iTunes is cooling down or incomplete
      const hasAudio = !!(deezerTrackId || itunesTrackId || previewUrl);
      const needsDeezerSearch = !hasAudio || !year || suspectComp || !itunesMeta || !itunesMeta.hasOriginalMatch;
      if (fetchJsonp && needsDeezerSearch) {
        const dzMeta = await findEarliestDeezerOriginalMeta(c.title, c.artist, fetchJsonp, albumYearCache, rateState);
        if (dzMeta) {
          if (!deezerTrackId && dzMeta.deezerTrackId) deezerTrackId = dzMeta.deezerTrackId;
          if (dzMeta.year && (!year || dzMeta.year < year)) {
            year = dzMeta.year;
          }
        }
      }

      songs.push({
        id: `${deckPrefix}_${i}`,
        title: cleanBaseTitle(c.title) || c.title,
        artist: c.artist || "Unbekannt",
        year: year || 2000,
        deezerTrackId,
        itunesTrackId,
        previewUrl
      });
    }

    if (onProgress) {
      onProgress({ processed: total, total, stage: "Fertig!" });
    }
    return songs;
  }

  async function importDeezerPlaylist(rawUrl, builtInDecks, onProgress, deps = {}) {
    const playlistId = extractDeezerPlaylistId(rawUrl);
    if (!playlistId) {
      throw new Error("Bitte einen gültigen öffentlichen Deezer-Playlist-Link einfügen.");
    }
    const fetchJsonp = deps.fetchJsonp || (root.TuneLineAudio && root.TuneLineAudio.fetchJsonp);
    if (!fetchJsonp) throw new Error("JSONP-Client nicht geladen.");

    if (onProgress) onProgress({ processed: 0, total: 0, stage: "Lade Deezer-Playlist…" });
    const meta = await fetchJsonp(`https://api.deezer.com/playlist/${encodeURIComponent(playlistId)}?output=jsonp`);
    if (!meta || meta.error) {
      throw new Error("Deezer-Playlist ist privat oder wurde nicht gefunden.");
    }

    const playlistTitle = (meta.title || "Deezer Playlist").trim();
    const candidates = [];
    const seen = new Set();
    let index = 0;

    while (candidates.length < MAX_IMPORT_SONGS) {
      const page = await fetchJsonp(
        `https://api.deezer.com/playlist/${encodeURIComponent(playlistId)}/tracks?output=jsonp&limit=100&index=${index}`
      );
      const data = (page && Array.isArray(page.data)) ? page.data : [];
      if (data.length === 0) break;

      for (const item of data) {
        if (!item) continue;
        const title = (item.title || item.title_short || "").trim();
        const artist = (item.artist && item.artist.name ? item.artist.name : "").trim();
        if (!title || !artist) continue;
        const key = `${artist.toLowerCase()}::${title.toLowerCase()}`;
        if (!seen.has(key)) {
          seen.add(key);
          candidates.push({
            title,
            artist,
            album: item.album && item.album.title ? item.album.title : "",
            sourceYear: extractYearFromDateString(item.release_date || (item.album && item.album.release_date)),
            deezerTrackId: item.id ? Number(item.id) : null,
            deezerAlbumId: item.album && item.album.id ? Number(item.album.id) : null
          });
          if (candidates.length >= MAX_IMPORT_SONGS) break;
        }
      }
      if (!page.next || data.length < 100) break;
      index += data.length;
    }

    if (candidates.length === 0) {
      throw new Error("Keine Songs in dieser Deezer-Playlist gefunden.");
    }

    const deckId = `dz_${playlistId}_${Date.now().toString(36)}`;
    const songs = await enrichCandidates(candidates, builtInDecks, deckId, onProgress, deps);
    const deck = {
      id: deckId,
      name: playlistTitle,
      subtitle: `${songs.length} Songs · Deezer-Import`,
      accentHex: "#A238FF",
      badgeIcon: "deezer",
      source: "DEEZER",
      sourceUrl: rawUrl.trim(),
      songs
    };
    saveCustomDeck(deck);
    return deck;
  }

  async function importYoutubeMusicPlaylist(rawUrl, builtInDecks, onProgress, deps = {}) {
    const playlistId = extractYoutubePlaylistId(rawUrl);
    if (!playlistId) {
      throw new Error("Bitte einen gültigen öffentlichen YouTube-Music- oder YouTube-Playlist-Link einfügen.");
    }
    const fetchFn = deps.fetchFn || (typeof fetch === "function" ? fetch : null);
    if (!fetchFn) throw new Error("Fetch API nicht verfügbar.");

    if (onProgress) onProgress({ processed: 0, total: 0, stage: "Lade YouTube-Music-Playlist…" });

    let playlistTitle = "";
    let rawTracks = [];

    // 1. Try local TuneLine server endpoint first (works 100% natively in Android App & PC/Mac local server!)
    try {
      const localRes = await fetchWithTimeout(
        `./__tuneline_ytm?list=${encodeURIComponent(playlistId)}`,
        { cache: "no-store" },
        18000,
        fetchFn
      );
      if (localRes && localRes.ok) {
        const data = await localRes.json();
        if (data && data.ok && Array.isArray(data.tracks) && data.tracks.length > 0) {
          playlistTitle = data.title || "";
          rawTracks = data.tracks;
        }
      }
    } catch (_) {
      // Static GitHub Pages without local proxy -> try CORS-enabled public Piped APIs below
    }

    // 2. Fallback for static GitHub Pages via public CORS-enabled Piped playlist APIs (paginated up to 500 tracks)
    if (rawTracks.length === 0) {
      const pipedHosts = deps.pipedHosts || [
        "https://pipedapi.kavin.rocks",
        "https://api.piped.private.coffee"
      ];
      for (const host of pipedHosts) {
        try {
          const res = await fetchWithTimeout(
            `${host}/playlists/${encodeURIComponent(playlistId)}`,
            { cache: "no-store" },
            9000,
            fetchFn
          );
          if (!res || !res.ok) continue;
          const data = await res.json();
          const streams = (data && Array.isArray(data.relatedStreams)) ? data.relatedStreams : [];
          if (streams.length > 0) {
            playlistTitle = data.name || "";
            rawTracks = streams.map((s) => ({
              title: s.title || "",
              artist: s.uploaderName || "",
              album: ""
            }));
            let nextpage = data.nextpage || null;
            for (let p = 0; p < 5 && nextpage && rawTracks.length < MAX_IMPORT_SONGS; p++) {
              try {
                const nextRes = await fetchWithTimeout(
                  `${host}/nextpage/playlists/${encodeURIComponent(playlistId)}?nextpage=${encodeURIComponent(nextpage)}`,
                  { cache: "no-store" },
                  9000,
                  fetchFn
                );
                if (!nextRes || !nextRes.ok) break;
                const nextData = await nextRes.json();
                const more = (nextData && Array.isArray(nextData.relatedStreams)) ? nextData.relatedStreams : [];
                if (!more.length) break;
                for (const s of more) {
                  rawTracks.push({ title: s.title || "", artist: s.uploaderName || "", album: "" });
                  if (rawTracks.length >= MAX_IMPORT_SONGS) break;
                }
                nextpage = nextData.nextpage || null;
              } catch (_) {
                break;
              }
            }
            break;
          }
        } catch (_) {}
      }
    }

    if (rawTracks.length === 0) {
      throw new Error(
        "YouTube-Music-Playlist konnte nicht geladen werden. Stelle sicher, dass sie öffentlich oder nicht gelistet ist (direkter YouTube-Import funktioniert am zuverlässigsten in der lokalen App / am lokalen Server)."
      );
    }

    const candidates = [];
    const seen = new Set();
    for (const item of rawTracks) {
      const cleaned = cleanYoutubeTrack(item.title, item.artist);
      if (!cleaned.title) continue;
      const key = `${cleaned.artist.toLowerCase()}::${cleaned.title.toLowerCase()}`;
      if (!seen.has(key)) {
        seen.add(key);
        candidates.push({
          title: cleaned.title,
          artist: cleaned.artist,
          album: item.album || "",
          sourceYear: null,
          deezerTrackId: null,
          deezerAlbumId: null
        });
        if (candidates.length >= MAX_IMPORT_SONGS) break;
      }
    }

    if (candidates.length === 0) {
      throw new Error("Keine Songs in dieser YouTube-Music-Playlist gefunden.");
    }

    const deckId = `ytm_${playlistId.slice(0, 18)}_${Date.now().toString(36)}`;
    const songs = await enrichCandidates(candidates, builtInDecks, deckId, onProgress, deps);
    const deck = {
      id: deckId,
      name: (playlistTitle || "YouTube Music Playlist").trim(),
      subtitle: `${songs.length} Songs · YouTube Music`,
      accentHex: "#FF0033",
      badgeIcon: "youtube",
      source: "YOUTUBE_MUSIC",
      sourceUrl: rawUrl.trim(),
      songs
    };
    saveCustomDeck(deck);
    return deck;
  }

  async function importCsvOrTextPlaylist(rawContent, customDeckName, builtInDecks, onProgress, deps = {}) {
    const parsed = parseCsvOrText(rawContent, customDeckName || "CSV / Text Playlist");
    if (!parsed.tracks.length) {
      throw new Error("Keine gültigen Song-Zeilen erkannt (Format: CSV mit Titel & Interpret oder „Interpret - Titel“).");
    }
    const deckId = `csv_${Date.now().toString(36)}`;
    const songs = await enrichCandidates(parsed.tracks, builtInDecks, deckId, onProgress, deps);
    const deck = {
      id: deckId,
      name: parsed.playlistTitle,
      subtitle: `${songs.length} Songs · CSV/Text-Import`,
      accentHex: "#3A86FF",
      badgeIcon: "csv",
      source: "CSV_TEXT",
      songs
    };
    saveCustomDeck(deck);
    return deck;
  }

  const exported = {
    MAX_IMPORT_SONGS,
    extractYearFromDateString,
    extractDeezerPlaylistId,
    extractYoutubePlaylistId,
    cleanBaseTitle,
    cleanYoutubeTrack,
    primaryArtistName,
    normalizeTrackKey,
    isLikelyCompilationOrRemaster,
    parseCsvOrText,
    buildLocalCatalogIndex,
    loadBuiltInDecks,
    loadCustomDecks,
    saveCustomDeck,
    deleteCustomDeck,
    updateCustomSongYear,
    loadHostSettings,
    saveHostSettings,
    loadSavedActiveDeckId,
    saveActiveDeckId,
    enrichCandidates,
    importDeezerPlaylist,
    importYoutubeMusicPlaylist,
    importCsvOrTextPlaylist
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = exported;
  } else {
    root.TuneLineImporter = exported;
  }
})(typeof window !== "undefined" ? window : globalThis);
