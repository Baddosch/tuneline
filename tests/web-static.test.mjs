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
  assert.equal(revealedState.canSwitchMode, true);
  assert.ok(revealedState.nextUp);
  assert.equal(revealedState.nextUp.nextGameMode, "CLASSIC");
});

test("WebGameEngine Battle Mode supports locked repositioning and scaled speed bonuses", () => {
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

  // Determine the correct slot for shared starter card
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

  // p1 repositions at +4s -> elapsed time updates to 4000ms (slower than p2!)
  now = 9000;
  assert.equal(engine.placeCard(p1.id, correctSlot).ok, true);
  p1View = engine.buildClientState(p1.id, null);
  assert.equal(p1View.battle.myElapsedMs, 4000);

  // p3 locks last at +5s -> instant reveal!
  now = 10000;
  assert.equal(engine.placeCard(p3.id, correctSlot).ok, true);
  assert.equal(engine.state.phase, "TURN_REVEALED");

  const outcomes = engine.state.battleReveal.outcomes;
  assert.equal(outcomes[0].playerId, p2.id); // Fastest (2s)
  assert.equal(outcomes[0].bonusPointsEarned, 2); // 3 players -> [+2, +1, 0]
  assert.equal(outcomes[1].playerId, p1.id); // Repositioned (4s)
  assert.equal(outcomes[1].bonusPointsEarned, 1);
  assert.equal(outcomes[2].playerId, p3.id); // 3rd (5s)
  assert.equal(outcomes[2].bonusPointsEarned, 0);

  assert.deepEqual(computeBattleSpeedBonuses(1), []);
  assert.deepEqual(computeBattleSpeedBonuses(2), [1]);
  assert.deepEqual(computeBattleSpeedBonuses(3), [2, 1]);
  assert.deepEqual(computeBattleSpeedBonuses(5), [3, 2, 1]);
});

test("WebPlaylistImporter parses Exportify CSV, plain text years (incl. 2019), and Deezer IDs", () => {
  assert.equal(importer.extractDeezerPlaylistId("https://www.deezer.com/de/playlist/908622995"), "908622995");
  assert.equal(importer.extractYearFromDateString("2019-11-29"), 2019);
  assert.equal(importer.extractYearFromDateString("2008-04-01"), 2008);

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

test("QR generator and all 9 built-in deck JSON files are valid", () => {
  const svg = qr.renderQrSvg("https://example.github.io/tuneline/?room=K7M4P9", 200);
  assert.ok(svg.startsWith("<svg "));
  assert.ok(svg.includes("</svg>"));

  const manifestPath = path.resolve("web/decks/manifest.json");
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
  assert.equal(manifest.length, 9);
  for (const entry of manifest) {
    const deckJson = JSON.parse(fs.readFileSync(path.resolve("web", entry.file), "utf8"));
    assert.ok(Array.isArray(deckJson) && deckJson.length >= 200, `${entry.id} should have >=200 songs`);
  }
});
