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
    "party hits", "oldies", "memories", "legende", "legenden", "singles", "hitsingles"
  ];

  function extractYearFromDateString(raw) {
    if (!raw) return null;
    const m = String(raw).match(/(19[3-9][0-9]|20[0-1][0-9]|202[0-9])/);
    return m ? parseInt(m[1], 10) : null;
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

  function cleanBaseTitle(raw) {
    return String(raw || "")
      .replace(/\s*[-–—]\s*(?:remaster(?:ed)?|radio edit|single version|album version|original mix|mono|stereo|\d{4}\s*remaster).*$/i, "")
      .replace(/\s*[(\[](?:[^)\]]*(?:remaster|edit|version|feat\.?|ft\.?|official|audio|video|remix|live|mix|anniversary|deluxe)[^)\]]*)[)\]]/gi, "")
      .replace(/\s+/g, " ")
      .trim();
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
    const res = await fetch("./decks/manifest.json", { cache: "no-cache" });
    if (!res.ok) throw new Error("Konnte Playlist-Katalog nicht laden.");
    const manifest = await res.json();

    const loaded = await Promise.all(
      manifest.map(async (entry) => {
        const dRes = await fetch(`./${entry.file}`, { cache: "force-cache" });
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

  async function findEarliestItunesOriginalYear(title, artist) {
    const fetchJsonp = root.TuneLineAudio && root.TuneLineAudio.fetchJsonp;
    if (!fetchJsonp) return null;
    try {
      const baseTitle = cleanBaseTitle(title);
      const primaryArtist = primaryArtistName(artist);
      const term = encodeURIComponent(`${primaryArtist} ${baseTitle}`);
      const data = await fetchJsonp(`https://itunes.apple.com/search?term=${term}&media=music&entity=song&limit=12`);
      const items = (data && Array.isArray(data.results)) ? data.results : [];
      const expectedKey = normalizeTrackKey(primaryArtist, baseTitle);
      let earliest = null;
      let fallbackEarliest = null;
      for (const item of items) {
        if (!item || !item.releaseDate) continue;
        const y = extractYearFromDateString(item.releaseDate);
        if (!y || y < 1935 || y > 2026) continue;
        const key = normalizeTrackKey(item.artistName, item.trackName);
        if (key !== expectedKey) continue;
        if (!fallbackEarliest || y < fallbackEarliest) fallbackEarliest = y;
        if (!isLikelyCompilationOrRemaster(item.collectionName, item.trackName)) {
          if (!earliest || y < earliest) earliest = y;
        }
      }
      return earliest || fallbackEarliest;
    } catch (_) {
      return null;
    }
  }

  async function enrichCandidates(candidates, builtInDecks, deckPrefix, onProgress) {
    const localIndex = buildLocalCatalogIndex(builtInDecks);
    const fetchJsonp = root.TuneLineAudio && root.TuneLineAudio.fetchJsonp;
    const songs = [];
    const total = candidates.length;

    for (let i = 0; i < total; i++) {
      const c = candidates[i];
      if (onProgress) {
        onProgress({ processed: i, total, stage: `Prüfe Erscheinungsjahre & Hörproben (${i + 1}/${total})…` });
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
      let itunesTrackId = null;
      let previewUrl = null;
      let albumTitle = c.album || "";

      // Lookup metadata via iTunes JSONP if year missing or compilation suspected or no pinned Deezer ID
      const suspectComp = isLikelyCompilationOrRemaster(albumTitle, c.title);
      if (fetchJsonp && (!year || suspectComp || !deezerTrackId)) {
        try {
          const baseTitle = cleanBaseTitle(c.title);
          const primaryArtist = primaryArtistName(c.artist);
          const term = encodeURIComponent(`${primaryArtist === "Unbekannt" ? "" : primaryArtist} ${baseTitle}`.trim());
          const data = await fetchJsonp(`https://itunes.apple.com/search?term=${term}&media=music&entity=song&limit=8`);
          const items = (data && Array.isArray(data.results)) ? data.results : [];
          const match = items.find((it) => it && it.previewUrl) || items[0];
          if (match) {
            if (!deezerTrackId && match.trackId) itunesTrackId = Number(match.trackId);
            if (!deezerTrackId && match.previewUrl) previewUrl = match.previewUrl;
            const matchYear = extractYearFromDateString(match.releaseDate);
            if (!albumTitle && match.collectionName) albumTitle = match.collectionName;
            if (!year && matchYear) year = matchYear;
            if (matchYear && year && matchYear < year && !isLikelyCompilationOrRemaster(match.collectionName, match.trackName)) {
              year = matchYear;
            }
          }
        } catch (_) {}
      }

      if (suspectComp || (year && year >= 1995 && isLikelyCompilationOrRemaster(albumTitle, c.title))) {
        const earliest = await findEarliestItunesOriginalYear(c.title, c.artist);
        if (earliest && (!year || earliest < year)) {
          year = earliest;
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

  async function importDeezerPlaylist(rawUrl, builtInDecks, onProgress) {
    const playlistId = extractDeezerPlaylistId(rawUrl);
    if (!playlistId) {
      throw new Error("Bitte einen gültigen öffentlichen Deezer-Playlist-Link einfügen.");
    }
    const fetchJsonp = root.TuneLineAudio && root.TuneLineAudio.fetchJsonp;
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
            deezerTrackId: item.id ? Number(item.id) : null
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
    const songs = await enrichCandidates(candidates, builtInDecks, deckId, onProgress);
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

  async function importCsvOrTextPlaylist(rawContent, customDeckName, builtInDecks, onProgress) {
    const parsed = parseCsvOrText(rawContent, customDeckName || "CSV / Text Playlist");
    if (!parsed.tracks.length) {
      throw new Error("Keine gültigen Song-Zeilen erkannt (Format: CSV mit Titel & Interpret oder „Interpret - Titel“).");
    }
    const deckId = `csv_${Date.now().toString(36)}`;
    const songs = await enrichCandidates(parsed.tracks, builtInDecks, deckId, onProgress);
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
    cleanBaseTitle,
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
    importDeezerPlaylist,
    importCsvOrTextPlaylist
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = exported;
  } else {
    root.TuneLineImporter = exported;
  }
})(typeof window !== "undefined" ? window : globalThis);
