import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const { WebGameEngine, computeBattleSpeedBonuses } = require("../web/static/engine.js");
const importer = require("../web/static/importer.js");
const qr = require("../web/static/qrcode.js");

function makeSampleDeck() {
  return {
    id: "deck_test",
    name: "Test Deck",
    songs: [
      { id: "s1", title: "Alpha", artist: "Artist A", year: 1975 },
      { id: "s2", title: "Beta", artist: "Artist B", year: 1985 },
      { id: "s3", title: "Gamma", artist: "Artist C", year: 1995 },
      { id: "s4", title: "Delta", artist: "Artist D", year: 2005 },
      { id: "s5", title: "Epsilon", artist: "Artist E", year: 2015 },
      { id: "s6", title: "Zeta", artist: "Artist F", year: 2022 }
    ]
  };
}

test("WebGameEngine enforces anti-spoiler in TURN_ACTIVE and handles Classic turn flow", () => {
  let now = 1000;
  const engine = new WebGameEngine({ clockNowMs: () => now });
  engine.setActiveDeck(makeSampleDeck());

  const p1 = engine.joinPlayer("Alice", "#FF4D6D", "🎧");
  const p2 = engine.joinPlayer("Bob", "#3A86FF", "🎸");
  assert.equal(engine.state.players.length, 2);

  const started = engine.startGame();
  assert.equal(started.ok, true);
  assert.equal(engine.state.phase, "TURN_ACTIVE");

  // Anti-spoiler check: client JSON in TURN_ACTIVE must NEVER expose mystery song details
  const mystery = engine.state.currentMysterySong;
  assert.ok(mystery);
  const clientState = engine.buildClientState(p1.id, { status: "PLAYING", positionMs: 1200, durationMs: 30000 });
  const serialized = JSON.stringify(clientState);
  assert.equal(serialized.includes(mystery.title), false);
  assert.equal(clientState.reveal, null);
  assert.equal(clientState.canSwitchMode, false);

  // Active player places card -> transitions to TURN_REVEALED
  const active = engine.getActivePlayer();
  const placed = engine.placeCard(active.id, 0);
  assert.equal(placed.ok, true);
  assert.equal(engine.state.phase, "TURN_REVEALED");

  // Bonus points (+1 title, +1 artist, +1 both = +3 total)
  const bRes = engine.setBonusConfirmation(active.id, true, true);
  assert.equal(bRes.ok, true);
  const revealedState = engine.buildClientState(p2.id, { status: "PAUSED" });
  assert.equal(revealedState.reveal.bonusPointsEarned, 3);
  // Mode switching is strictly forbidden while a game is active (including Reveal screen)
  assert.equal(revealedState.canSwitchMode, false);
  assert.equal(engine.setGameMode("BATTLE").ok, false);
  assert.ok(revealedState.nextUp);
  assert.equal(revealedState.nextUp.nextGameMode, "CLASSIC");

  // Returning to lobby allows mode switching again
  engine.returnToLobby();
  assert.equal(engine.buildClientState(p1.id, null).canSwitchMode, true);
  assert.equal(engine.setGameMode("BATTLE").ok, true);
});

test("WebGameEngine Battle Mode unlogs held card on unplace and prevents premature reveal", () => {
  let now = 5000;
  const engine = new WebGameEngine({
    clockNowMs: () => now,
    initialSettings: { gameMode: "BATTLE", targetCards: 10, turnDurationSec: 45, snippetDurationSec: 30 }
  });
  engine.setActiveDeck(makeSampleDeck());
  const p1 = engine.joinPlayer("Anna", "#FF4D6D", "🎧");
  const p2 = engine.joinPlayer("Ben", "#3A86FF", "🎸");
  const p3 = engine.joinPlayer("Cara", "#10B981", "🎤");

  assert.equal(engine.startGame().ok, true);
  const mystery = engine.state.currentMysterySong;
  engine.onAudioStartedPlaying(mystery.id);

  const starterYear = engine.state.players[0].timeline[0].year;
  const correctSlot = mystery.year < starterYear ? 0 : 1;

  // p1 locks early at +1s
  now = 6000;
  assert.equal(engine.placeCard(p1.id, correctSlot).ok, true);
  let p1View = engine.buildClientState(p1.id, null);
  assert.equal(p1View.battle.mySubmitted, true);
  assert.equal(p1View.battle.mySubmittedSlot, correctSlot);
  assert.equal(p1View.battle.myElapsedMs, 1000);

  // p2 locks at +2s
  now = 7000;
  assert.equal(engine.placeCard(p2.id, correctSlot).ok, true);

  // p1 picks up their card to move it -> immediately unlogged ("nicht eingeloggt")!
  now = 8000;
  assert.equal(engine.handleRpc("/api/unplace", { playerId: p1.id }, null).ok, true);
  p1View = engine.buildClientState(p1.id, null);
  assert.equal(p1View.battle.mySubmitted, false);
  assert.equal(p1View.battle.mySubmittedSlot, null);
  assert.equal(p1View.battle.submittedCount, 1);

  // While p1 is holding the card, p3 locks at +3.5s -> must NOT reveal yet because p1 is not logged in!
  now = 8500;
  assert.equal(engine.placeCard(p3.id, correctSlot).ok, true);
  assert.equal(engine.state.phase, "TURN_ACTIVE");
  assert.equal(engine.buildClientState(p1.id, null).battle.submittedCount, 2);

  // p1 places the card back down at +4s -> NOW all 3 are logged in -> reveal triggers with p1 at 4000ms!
  now = 9000;
  assert.equal(engine.placeCard(p1.id, correctSlot).ok, true);
  assert.equal(engine.state.phase, "TURN_REVEALED");

  const outcomes = engine.state.battleReveal.outcomes;
  assert.equal(outcomes[0].playerId, p2.id); // Fastest (2s)
  assert.equal(outcomes[0].bonusPointsEarned, 2); // 3 players -> [+2, +1, 0]
  assert.equal(outcomes[1].playerId, p3.id); // 2nd (3.5s)
  assert.equal(outcomes[1].bonusPointsEarned, 1);
  assert.equal(outcomes[2].playerId, p1.id); // Repositioned (4s)
  assert.equal(outcomes[2].bonusPointsEarned, 0);

  assert.deepEqual(computeBattleSpeedBonuses(1), []);
  assert.deepEqual(computeBattleSpeedBonuses(2), [1]);
  assert.deepEqual(computeBattleSpeedBonuses(3), [2, 1]);
  assert.deepEqual(computeBattleSpeedBonuses(5), [3, 2, 1]);
});

test("WebPlaylistImporter resolves real release years for Deezer playlists via /track and /album", async () => {
  const mockFetchJsonp = async (url) => {
    if (url.includes("/playlist/12345?")) {
      return { id: 12345, title: "80s & 90s Mix" };
    }
    if (url.includes("/playlist/12345/tracks")) {
      // Mirrors real Deezer API: playlist/tracks omits release_date on items!
      return {
        data: [
          {
            id: 111,
            title: "Take on Me",
            artist: { name: "a-ha" },
            album: { id: 901, title: "Hunting High and Low" }
          },
          {
            id: 222,
            title: "Smells Like Teen Spirit",
            artist: { name: "Nirvana" },
            album: { id: 902, title: "Nevermind" }
          },
          {
            id: 333,
            title: "Come As You Are",
            artist: { name: "Nirvana" },
            album: { id: 902, title: "Nevermind" }
          }
        ]
      };
    }
    if (url.includes("/track/111")) {
      return { id: 111, release_date: "1985-05-31", album: { id: 901, title: "Hunting High and Low", release_date: "1985-06-01" } };
    }
    if (url.includes("/track/222")) {
      return { id: 222, release_date: "0000-00-00", album: { id: 902, title: "Nevermind" } };
    }
    if (url.includes("/album/902")) {
      return { id: 902, title: "Nevermind", release_date: "1991-09-24" };
    }
    return {};
  };

  // Even when iTunes is unavailable/blocked, Deezer /track and /album must resolve exact years (never 2000!)
  const mockFetchFail = async () => { throw new Error("CORS blocked"); };

  const deck = await importer.importDeezerPlaylist(
    "https://www.deezer.com/de/playlist/12345",
    [],
    null,
    { fetchJsonp: mockFetchJsonp, fetchFn: mockFetchFail, deezerSpacingMs: 0 }
  );

  assert.equal(deck.name, "80s & 90s Mix");
  assert.equal(deck.songs.length, 3);
  assert.equal(deck.songs[0].year, 1985);
  assert.equal(deck.songs[1].year, 1991);
  // 3rd song shares album 902 -> resolved directly from albumYearCache as 1991!
  assert.equal(deck.songs[2].year, 1991);
});

test("WebPlaylistImporter parses Exportify CSV, plain text years (incl. 2019), and Deezer IDs", () => {
  assert.equal(importer.extractDeezerPlaylistId("https://www.deezer.com/de/playlist/908622995"), "908622995");
  assert.equal(importer.extractYearFromDateString("2019-11-29"), 2019);
  assert.equal(importer.extractYearFromDateString("2008-04-01"), 2008);
  assert.equal(importer.extractYearFromDateString("0000-00-00"), null);

  const csv = "\uFEFFTrack Name,Artist Name(s),Album Name,Release Date\n" +
    '"Bohemian Rhapsody - Remastered 2011","Queen","Greatest Hits","2011-01-01"\n' +
    '"Blinding Lights","The Weeknd","After Hours","2019-11-29"\n';
  const parsedCsv = importer.parseCsvOrText(csv, "My Export");
  assert.equal(parsedCsv.playlistTitle, "My Export");
  assert.equal(parsedCsv.tracks.length, 2);
  assert.equal(parsedCsv.tracks[0].artist, "Queen");
  assert.equal(parsedCsv.tracks[1].sourceYear, 2019);
  assert.equal(importer.isLikelyCompilationOrRemaster("Greatest Hits", "Bohemian Rhapsody"), true);
  assert.equal(importer.isLikelyCompilationOrRemaster("After Hours", "Blinding Lights"), false);

  const text = "1. Prince - Purple Rain (1984)\n2) The Weeknd – Blinding Lights [2019]";
  const parsedText = importer.parseCsvOrText(text);
  assert.equal(parsedText.tracks.length, 2);
  assert.equal(parsedText.tracks[1].sourceYear, 2019);
});

test("QR generator and all 8 built-in deck JSON files are valid", () => {
  const svg = qr.renderQrSvg("https://example.github.io/tuneline/?room=K7M4P9", 200);
  assert.ok(svg.startsWith("<svg "));
  assert.ok(svg.includes("</svg>"));

  const manifestPath = path.resolve("web/decks/manifest.json");
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
  assert.equal(manifest.length, 8);
  for (const entry of manifest) {
    const deckJson = JSON.parse(fs.readFileSync(path.resolve("web", entry.file), "utf8"));
    assert.ok(Array.isArray(deckJson) && deckJson.length >= 200, `${entry.id} should have >=200 songs`);
  }
});

test("Local LAN host server serves web/ assets, __tuneline_lan.json, and blocks path traversal", async () => {
  const { createLocalHostServer, sanitizeWebPath } = await import("../scripts/host-local.mjs");

  assert.equal(sanitizeWebPath("/"), "index.html");
  assert.equal(sanitizeWebPath("/styles.css?v=1"), "styles.css");
  assert.equal(sanitizeWebPath("/../README.md"), null);
  assert.equal(sanitizeWebPath("/%2e%2e/package.json"), null);

  const { server, setPort } = createLocalHostServer(path.resolve("web"));
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  setPort(port);

  try {
    const indexRes = await fetch(`http://127.0.0.1:${port}/`);
    assert.equal(indexRes.status, 200);
    const html = await indexRes.text();
    assert.ok(html.includes("TuneLine"));

    const lanRes = await fetch(`http://127.0.0.1:${port}/__tuneline_lan.json`);
    assert.equal(lanRes.status, 200);
    const lanInfo = await lanRes.json();
    assert.equal(lanInfo.isLocalHostServer, true);
    assert.equal(lanInfo.localSignaling, true);
    assert.equal(lanInfo.port, port);
    assert.ok(Array.isArray(lanInfo.ips));

    // Verify local WebRTC signaling relay (create -> send offer -> poll host -> send answer -> poll client -> close)
    const createRes = await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=create&room=K7M4P9`, { method: "POST" });
    assert.equal(createRes.status, 200);
    assert.equal((await createRes.json()).room, "K7M4P9");

    const offerRes = await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=send&room=K7M4P9&to=host`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ from: "p_test", type: "offer", sdp: { type: "offer", sdp: "v=0" } })
    });
    assert.equal(offerRes.status, 200);

    const hostPoll = await (await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=poll&room=K7M4P9&peer=host`)).json();
    assert.equal(hostPoll.ok, true);
    assert.equal(hostPoll.messages.length, 1);
    assert.equal(hostPoll.messages[0].from, "p_test");
    assert.equal(hostPoll.messages[0].type, "offer");

    const answerRes = await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=send&room=K7M4P9&to=p_test`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ from: "host", type: "answer", sdp: { type: "answer", sdp: "v=0" } })
    });
    assert.equal(answerRes.status, 200);

    const clientPoll = await (await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=poll&room=K7M4P9&peer=p_test`)).json();
    assert.equal(clientPoll.messages.length, 1);
    assert.equal(clientPoll.messages[0].type, "answer");

    const closeRes = await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=close&room=K7M4P9`, { method: "POST" });
    assert.equal(closeRes.status, 200);
    const missingRoomRes = await fetch(`http://127.0.0.1:${port}/__tuneline_signal?action=poll&room=K7M4P9&peer=host`);
    assert.equal(missingRoomRes.status, 404);

    const { default: http } = await import("node:http");
    const blockedStatus = await new Promise((resolve, reject) => {
      http.get({ hostname: "127.0.0.1", port, path: "/%2e%2e/README.md" }, (res) => {
        res.resume();
        resolve(res.statusCode);
      }).on("error", reject);
    });
    assert.equal(blockedStatus, 403);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});
