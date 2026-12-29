# ◉ TuneLine Web

**Das Musik-Zeitachsen-Partyspiel – direkt im Browser per WebRTC.**

Hört 30-Sekunden-Hörproben, zieht verdeckte Musikkarten per Drag & Drop an die richtige Stelle eurer chronologischen Zeitachse und sammelt Karten sowie Extrapunkte. Komplett statisch für **GitHub Pages** – kein eigener Server, kein Account und keine App-Installation nötig.

---

## Screenshots

### Startseite – Raum hosten oder per WebRTC beitreten
Ein Gerät erstellt mit einem Klick einen Raum inkl. Raum-Code & QR-Code (und kann direkt selbst mitspielen). Alle anderen treten einfach per Code oder QR-Scan im Browser bei.

![TuneLine Startseite – Raum hosten oder beitreten](docs/screenshots/launcher.png)

### Spiel-UI – Drag & Drop auf der Musik-Zeitachse
Verdeckte Musikkarten werden direkt in die passende Lücke der farbigen Ära-Karten gezogen – inklusive synchronisiertem Zug-Timer, Vollbild-Modus (mit aktivem Bildschirm) und Rangliste.

![TuneLine Spiel-UI – Drag & Drop auf der Zeitachse](docs/screenshots/gameplay.png)

### Auflösungsbildschirm – 3D-Kartenflip & Extrapunkte
Nach dem Ablegen dreht sich die Karte für alle sichtbar um, zeigt Erscheinungsjahr, Titel & Interpret und erlaubt die Vergabe von Bonus-Sternen (inkl. 1-Sekunden-Schutz vor versehentlichem Wegklicken).

![TuneLine Auflösung – 3D-Flip und Extrapunkte](docs/screenshots/reveal.png)

### Host-Menü – QR-Einladung & Steuerung
Über das Host-Menü lassen sich der Einladungs-QR-Code anzeigen, Spieler verwalten sowie der Spielmodus zwischen den Partien wechseln.

![TuneLine Host-Menü – QR-Code und Bühne](docs/screenshots/host-menu.png)

### Playlists & Import (9 Decks + Deezer & CSV/Text)
Neben 9 eingebauten Decks lassen sich öffentliche Deezer-Playlists und CSV-/Text-Listen direkt im Browser importieren.

![TuneLine Playlists – Deezer-Import und 9 eingebaute Decks](docs/screenshots/playlists.png)

---

## Highlights & Spielmodi

- **Peer-to-Peer Multiplayer via WebRTC:** Verbindung per 6-stelligem Raum-Code oder QR-Link (`?room=XXXXXX`) über PeerJS – der Host spielt bei Bedarf nahtlos am selben Gerät mit.
- **Zwei Spielmodi** *(frei wählbar in Lobby & nach Spielende)*:
  - **🎲 Klassisch:** Reihum sortiert der aktive Spieler die verdeckte Karte ein; die anderen schauen live zu. Für Titel & Interpret gibt es bis zu +3 Extrapunkte.
  - **⚔️ Battle:** Alle starten mit derselben Startkarte und legen denselben Song gleichzeitig ein. Wer die Karte nochmal anhebt, gilt erst wieder als eingeloggt, sobald sie liegt – richtige und schnelle Tipps erhalten gestaffelte Speed-Extrapunkte.
- **9 eingebaute Playlists (> 2.600 Songs):** Direkte 30-Sekunden-Hörproben ohne Login.
- **Eigene Playlists importieren:**
  - **Öffentliche Deezer-Links** (bis 500 Songs) mit automatischer Auslesung der echten Erscheinungsjahre & Anti-Best-Of-Korrektur.
  - **CSV- & Text-Import** (z. B. Exportify, Soundiiz, TuneMyMusic oder `Interpret - Titel (Jahr)`), inkl. nachträglichem Jahres-Editor.
- **Mobil-optimiert:** Querformat-Unterstützung, Vollbild-Modus mit Screen Wake Lock (Display bleibt wach) und Touch-Drag-&-Drop.

---

## Eingebaute Musik-Decks

| Playlist | Umfang | Beschreibung |
| :--- | :---: | :--- |
| **All-Time Kult-Hits** | 300 Songs | Legendäre Songs von 1939 bis 2026 |
| **Hitster Classic (DE)** | 308 Songs | Kult-Klassiker der deutschen Classic-Edition |
| **Pop-Hits 1950–Heute** | 300 Songs | Große Pop-Hits aus acht Jahrzehnten |
| **Rock, Punk & Metal** | 300 Songs | Gitarren-Hymnen aus 8 Jahrzehnten |
| **Deutsch-Pop, Schlager & NDW** | 300 Songs | Deutschsprachige Klassiker & Hits |
| **Party, Disco & Dancefloor** | 300 Songs | Tanz- & Club-Evergreens quer durch die Zeit |
| **Pop Party Hits 2000er** | 280 Songs | Pop- & Party-Hits von 2000 bis heute |
| **Party Pop Hits 1990–2020** | 280 Songs | Party-Pop & Dancefloor-Knaller aus drei Jahrzehnten |
| **Alternative Rock & Metal** | 280 Songs | Alternative-Rock- & Metal-Hymnen |

---

## Schnellstart & Deployment

### Lokal testen
Da die Anwendung rein statisch im Ordner `web/` liegt, reicht ein beliebiger lokaler Webserver:

```bash
npx serve web
# oder mit Python:
python3 -m http.server 8080 --directory web
```

Anschließend im Browser `http://localhost:8080` öffnen.

### GitHub Pages Deployment
Das Repository enthält einen fertigen GitHub-Actions-Workflow unter `.github/workflows/pages.yml`, der den Ordner `web/` automatisch bei jedem Push auf `main` / `master` auf **GitHub Pages** veröffentlicht (in den Repository-Einstellungen unter *Settings → Pages → Source: GitHub Actions* aktivieren).

### Tests ausführen
```bash
node --test tests/web-static.test.mjs
```

---

## Projektstruktur

```text
├── web/                        # Statische WebApp (Deployment-Quelle für GitHub Pages)
│   ├── index.html              # Haupt-Oberfläche (Join, Lobby, Spieltisch, Reveal, Siegerehrung)
│   ├── styles.css              # Spiel- & Karten-Styling inkl. 3D-Flip & Animationen
│   ├── app.js                  # Spielclient, Drag & Drop, Timer, Wake Lock
│   ├── decks/                  # 9 kuratierte JSON-Playlists + manifest.json
│   └── static/                 # Host-Engine, WebRTC (PeerJS), Audio-Player, Importer, Host-UI
├── docs/screenshots/           # Screenshots für diese README
├── tests/web-static.test.mjs   # Unit-Tests für Engine, Battle-Modus, Importer & Decks
└── .github/workflows/pages.yml # Automatisches GitHub-Pages-Deployment
```
