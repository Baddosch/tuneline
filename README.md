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

### Playlists & Import (8 Decks + Deezer, YouTube Music & CSV/Text)
Neben 8 eingebauten Decks lassen sich öffentliche Deezer-Playlists, YouTube-Music-Playlists und CSV-/Text-Listen direkt im Browser importieren.

![TuneLine Playlists – Deezer-Import und eingebaute Decks](docs/screenshots/playlists.png)

---

## Highlights & Spielmodi

- **Peer-to-Peer Multiplayer via WebRTC:** Verbindung per 6-stelligem Raum-Code oder QR-Link (`?room=XXXXXX`) über PeerJS – der Host spielt bei Bedarf nahtlos am selben Gerät mit.
- **Zwei Spielmodi** *(frei wählbar in Lobby & nach Spielende)*:
  - **🎲 Klassisch:** Reihum sortiert der aktive Spieler die verdeckte Karte ein; die anderen schauen live zu. Für Titel & Interpret gibt es bis zu +3 Extrapunkte.
  - **⚔️ Battle:** Alle starten mit derselben Startkarte und legen denselben Song gleichzeitig ein. Wer die Karte nochmal anhebt, gilt erst wieder als eingeloggt, sobald sie liegt – richtige und schnelle Tipps erhalten gestaffelte Speed-Extrapunkte.
- **8 eingebaute Playlists (> 2.300 Songs):** Direkte 30-Sekunden-Hörproben ohne Login.
- **Eigene Playlists importieren** *(ermittelt automatisch das früheste Jahr der Erstveröffentlichung statt späterer Remaster/Best-Of-Alben)*:
  - **Öffentliche Deezer-Links** (bis 500 Songs) mit automatischer Erstveröffentlichungs-Auflösung.
  - **YouTube Music / YouTube Playlists** (bis 500 Songs, öffentliche & nicht gelistete Links) inkl. automatischer Erstveröffentlichung & 30s-Hörproben.
  - **CSV- & Text-Import** (z. B. Exportify, Soundiiz, TuneMyMusic oder `Interpret - Titel (Jahr)`), inkl. nachträglichem Jahres-Editor.
- **Mobil-optimiert:** Querformat-Unterstützung, Vollbild-Modus mit Screen Wake Lock (Display bleibt wach) und Touch-Drag-&-Drop.

---

## Eingebaute Musik-Decks

| Playlist | Umfang | Beschreibung |
| :--- | :---: | :--- |
| **All-Time Kult-Hits** | 300 Songs | Legendäre Songs von 1939 bis 2026 |
| **Pop-Hits 1950–Heute** | 300 Songs | Große Pop-Hits aus acht Jahrzehnten |
| **Rock, Punk & Metal** | 300 Songs | Gitarren-Hymnen aus 8 Jahrzehnten |
| **Deutsch-Pop, Schlager & NDW** | 300 Songs | Deutschsprachige Klassiker & Hits |
| **Party, Disco & Dancefloor** | 300 Songs | Tanz- & Club-Evergreens quer durch die Zeit |
| **Pop Party Hits 2000er** | 280 Songs | Pop- & Party-Hits von 2000 bis heute |
| **Party Pop Hits 1990–2020** | 280 Songs | Party-Pop & Dancefloor-Knaller aus drei Jahrzehnten |
| **Alternative Rock & Metal** | 280 Songs | Alternative-Rock- & Metal-Hymnen |

---

## Schnellstart & Hosting

### Option 1: Lokal am PC / Mac hosten (ohne GitHub Pages)
Starte den eingebauten lokalen Webserver (benötigt nur Node.js, keine zusätzlichen Pakete):

```bash
node scripts/host-local.mjs
```

- Der Server startet automatisch im lokalen WLAN (`0.0.0.0:8080`, optional eigener Port via `PORT=8088 node scripts/host-local.mjs`).
- Öffne die angezeigte Adresse (`http://localhost:8080` oder deine WLAN-IP) im Browser und starte einen Raum.
- Der **QR-Code & Einladungslink** verwenden automatisch deine echte **WLAN-IP** (`http://192.168.x.x:8080/?room=XXXXXX`) statt `localhost` – Freunde im selben WLAN scannen einfach den QR-Code und spielen sofort per WebRTC mit.

### Option 2: Direkt über die Android-App im WLAN / Hotspot hosten
Die Android-App startet beim Öffnen automatisch einen eingebauten lokalen HTTP-Server auf deinem Handy und lädt dieselbe Web-Oberfläche:

- Verbinde dein Handy mit dem gemeinsamen WLAN oder schalte deinen mobilen Hotspot ein.
- Tippe auf **„Neuen Raum hosten“** – die App erkennt deine WLAN-/Hotspot-IP automatisch (und lässt sich bei Bedarf jederzeit über **„↻ WLAN-IP“** aktualisieren).
- Freunde scannen einfach den QR-Code mit ihrem Handy-Browser und verbinden sich direkt per WebRTC – komplett ohne GitHub Pages.

### Option 3: GitHub Pages Deployment
Das Repository enthält weiterhin einen fertigen GitHub-Actions-Workflow unter `.github/workflows/pages.yml`, der den Ordner `web/` automatisch bei jedem Push auf `main` / `master` auf **GitHub Pages** veröffentlicht (*Settings → Pages → Source: GitHub Actions*).

### Tests ausführen
```bash
node --test tests/web-static.test.mjs
```

---

## Projektstruktur

```text
├── web/                        # Statische WebApp (shared für Lokal-Server, Android & GitHub Pages)
│   ├── index.html              # Haupt-Oberfläche (Join, Lobby, Spieltisch, Reveal, Siegerehrung)
│   ├── styles.css              # Spiel- & Karten-Styling inkl. 3D-Flip & Animationen
│   ├── app.js                  # Spielclient, Drag & Drop, Timer, Wake Lock
│   ├── decks/                  # 8 kuratierte JSON-Playlists + manifest.json
│   └── static/                 # Host-Engine, WebRTC (PeerJS), Audio-Player, Importer, Host-UI
├── scripts/host-local.mjs      # Zero-Dependency LAN-Host-Server für PC/Mac (ohne GitHub Pages)
├── app/                        # Android-Host-App mit eingebettetem lokalen WLAN-Webserver
├── docs/screenshots/           # Screenshots für diese README
├── tests/web-static.test.mjs   # Unit-Tests für Engine, Battle-Modus, Importer, Decks & LAN-Server
└── .github/workflows/pages.yml # Automatisches GitHub-Pages-Deployment
```
