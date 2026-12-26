# Tag & Seek — worldwide Android playtest build v3.0

A native Android outdoor multiplayer game with a shared FastAPI server. Play anywhere, with **2–32 players or teams** and any mix of at least one seeker and one runner/hider. One designated phone represents each slot. All players must use v3 and the v3 server.

## Quick start (play over mobile data anywhere)

### 1. Deploy the shared API once

You need a publicly reachable **HTTPS** backend. The included `render.yaml` configures one Render Python web service, or use another compatible HTTPS Python host.

1. Extract the archive and open its `tag-seek-v3` folder. Create a new GitHub repository (private is fine; do not initialise it with a README). Run the following inside that folder:

```sh
git init
git add .
git commit -m "Initial Tag and Seek v3"
git branch -M main
git remote add origin https://github.com/YOUR_USERNAME/tag-seek.git
git push -u origin main
```

If you have already pushed v2, replace the files in your existing repository with v3, keeping the existing `.git` folder. Commit and push your changes; you do not need a new repository.

2. In Render create a **Blueprint** from the repo. Alternatively create a Python Web Service with root `backend`, build `pip install -r requirements.txt`, start `uvicorn main:app --host 0.0.0.0 --port $PORT --workers 1`, health check `/health`, free instance if available. Use **one** worker and instance. If you have an existing v2 service, redeploy it after pushing v3.
3. Wait until deploy succeeds. Visit `https://YOUR-SERVICE.onrender.com/health` and confirm `{"ok":true,"game":"Tag & Seek","version":3}`. Copy only the HTTPS origin, without `/health`.
4. Install `Tag-and-Seek-3.0.apk` on each Android phone (Android 8 or later). **If v2 is installed, uninstall it first:** v3 uses a different test signing key and Android will reject an in-place update. Enter the same HTTPS API origin on each phone. If the free server is asleep, open `/health` in a browser and wait for it to respond before starting.

**The API is not already deployed.** No player accounts are required. The server stores active rooms only in memory and will lose them if restarted, so do not redeploy during a game. Use a single instance. Render free services may sleep after inactivity and have service limitations; check the current dashboard for availability. Background polling normally keeps an active game connected.

### 2. Create and join a lobby

1. Host selects Create a lobby, then **Tag** or **Hide & Seek**. Enter the number of runners/hiders and seekers. Examples: 1 runner + 2 seekers, 4 hiders + 2 seekers, or 3 runners + 5 seekers.
2. Select random starting roles or manually choose the initial runners/hiders. Each slot can have a custom name; Team 1 is the host. For Hide & Seek, also select whether caught hiders are **eliminated** or **converted into seekers**.
3. Set a head start (15–1800 seconds, default 300), and choose destinations (Tag) or zone (Hide & Seek). The map picker starts with a worldwide view; pan and zoom, tap a pin and select Use point, or enter latitude and longitude directly. Points are editable and not tied to any country. Map tiles require internet. Playable map latitudes are 85°S to 85°N (Web Mercator coverage).
4. Share the private eight-character lobby code with the other players/teams, who join and select an available slot. One designated phone per slot.
5. Every slot explicitly enables GPS sharing and grants precise location and preferably notifications. The app uses a foreground service designed to keep GPS active during screen lock. Once all configured slots are ready, host starts.

### Tag mode

- Configure a separate destination label and map point for every team. Verify all pins and travel times before the event; the app does not balance public-transport schedules.
- Seekers see each active, unprotected runner's latest GPS position after the initial head start. Seekers' coordinates are never returned to other teams. Runners see only their own location and destination.
- A confirmed photo catch awards the seeker **1 point**. The seeker becomes a runner and the caught runner becomes a seeker. Only the newly promoted runner receives a fresh head start; the other runners and seekers continue uninterrupted. The new runner's location is hidden from seekers during protection. Seekers should respect head starts by agreement.
- Distinct seeker/runner pairs can submit and review catches simultaneously.
- First active runner reporting an accurate location within 100 m of its team's finish wins (including during its head start). A seeker arriving at its finish cannot win. A submitted catch takes precedence for the involved teams until reviewed; pause movement while reviewing.

### Hide & Seek mode

- Select a zone centre anywhere on the world map, initial radius (default 1500 m), smaller final radius (default 150 m), and search duration (default 45 minutes). The playable zone is a shaded blue circle; its radius contracts continuously and linearly over the search duration after the head start, ending at the final radius.
- Seekers see the zone and their own GPS, **not the hiders' GPS**. Hiders cannot see seekers or other hiders. The timer and current radius are synchronized from server time.
- The host's catch rule determines what happens to a caught hider: **Eliminate** removes them from active play; **Convert** changes their role to seeker so they can hunt remaining hiders and score points.
- The catcher always earns **1 point per confirmed photo** in either rule. The game continues until all hiders have been found/eliminated or the timer ends. If nobody survives, the current seekers win as a side (including converted hiders). If the timer ends with one or more surviving hiders, those hiders win.
- The hiders must stay inside the zone after the head start. A small GPS accuracy buffer avoids edge jitter; a 30-second outside-zone grace period gives a chance to move back inside. A hider who remains outside after the grace period is eliminated, regardless of catch-rule selection, with no point awarded to anyone. At the final deadline a hider needs a fresh fix inside the final zone to survive; if fresh GPS is unavailable, there is up to 45 seconds for recovery. Seekers should remain in the designated safe area by agreement.
- Photos submitted before the deadline can be reviewed during the 90-second review window. Separate seeker/hider pairs can submit and review catches simultaneously.

### Scoring

The scoreboard shows each slot's persistent catch points and current role. One accepted catch equals one point in both modes. Rejected, expired, duplicate or unconfirmed claims and zone violations give no points. Points do not determine the game winner; victory is based on the rules above.

### Photo catch (both modes)

1. Find the runner or hider safely in person. On the seeker's phone choose the target by name, then **Take catch photo**. The app opens the device camera, not the gallery. Photograph only a consenting game participant; avoid bystanders. Preview, then Submit.
2. The server checks current roles, role versions, fresh GPS on both teams, proximity within 150 m, head start, photo freshness, JPEG format, and whether either participant is already involved in a pending catch. A valid claim is sent for review to the photographed team's phone.
3. The photographed team sees the evidence and can Confirm catch or Reject photo. The server automatically applies the selected mode-specific outcome after approval and awards the catch point exactly once. No catch code is needed. Claims expire after 90 seconds; if rejected/expired, no catch is counted. Pause movement while reviewing and settle disagreements in person. No automatic facial recognition or image-subject identification is performed.
4. Photos are resized to a small JPEG, stripped of metadata by re-encoding, kept only in the pending claim on the server, and removed after confirmation, rejection, expiry, cancellation, or room expiry. Recipient preview is cached in memory, not persisted in the app session. A camera image is temporarily written to the app cache and removed after capture processing. Some external camera apps may retain their own copy; always obtain consent. Never enable request-body logging. Use HTTPS for actual events.

GPS is approximate and can be spoofed; the photo and approval are a fair-play mechanism, not proof against sophisticated cheating. Tags are proximity-checked but do not require physical contact or running. Do not follow anyone who has not consented to play; agree on boundaries, safe routes and privacy. A pending claim may be rejected by the target, so players must agree to review honestly.

Movement challenges and transport tokens are deliberately not implemented yet. Stop tracking via the app or persistent service notification at any time. Leaving an active game cancels it; eliminated or surviving hiders can leave without cancelling. An unreachable expired lobby can be forgotten locally. Do not intentionally pause GPS during play. Rooms expire after 12 hours and have no location history.

## Local playtest

From the project directory:

```sh
python -m venv .venv
# Windows PowerShell: .\.venv\Scripts\Activate.ps1
# macOS/Linux: source .venv/bin/activate
pip install -r backend/requirements.txt
cd backend
python -m uvicorn main:app --host 0.0.0.0 --port 8000 --workers 1
```

Connect all phones to the same trusted Wi-Fi. Enter the host computer's private IPv4 address with port 8000, e.g. `http://192.168.1.50:8000`. Allow port 8000 only on the trusted private network if your firewall requires it. Do not expose an unencrypted HTTP server to the internet. Android emulator: `http://10.0.2.2:8000`.

## Architecture and verification

- `android/`: native Android Java, API 26 minimum, target API 34, compile API 35. Native location foreground service, camera capture via a restricted temporary content URI, and interactive map + point picker with bundled Leaflet (BSD license) and OpenStreetMap raster tiles with attribution. External tile requests disclose the approximate map view to the tile provider. Map tiles require connectivity; positioning and game-state communication do not depend on map tile availability.
- `backend/main.py`: FastAPI state machine, in-memory rooms, random team bearer tokens, server-side role-filtered responses, ephemeral photo validation using Pillow, game timers and zone evaluation on server time. Do not scale beyond one instance/worker without reworking storage and concurrency. The service has basic input/size limits; add rate limiting and durable state before public production use.
- Android polls every ~2 seconds plus network/device delays. GPS fixes are sent as available; role notifications run while the foreground service is active. Android can still stop services due to battery restrictions, revoked permissions or force-stop. Test screen-lock tracking with all phones before playing.
- Backend location fixes are cleared on game finish/cancel and rooms expire; only the latest fix per team is stored. Photo data is not shared with uninvolved teams, and the photographed team alone can accept or reject. HTTP proxy/provider access logs may remain; request bodies must not be logged.
- Open `android/` in Android Studio with JDK 17+ and Android SDK Platform 35; build the APK using Gradle. The included APK is a test-signed build, not a Play Store release. If rebuilt with another signing key, uninstall the earlier build before installing.

Run backend tests:

```sh
cd backend
pip install -r requirements-dev.txt
python -m unittest -v
```

The twelve automated tests cover configuration (2–32 slots), manual/random roles, authorization, multiple runners, independent head starts, role-change GPS invalidation, simultaneous catches, score accounting, photo review and privacy, proximity, tag victory, hide-and-seek elimination/conversion, shrinking zones and deadlines, and cancellation. The Android source compiled and APK signature and alignment verified. Physical Android camera provider behavior, map tap interaction, GPS, locked-screen tracking, notifications, and real-device sideloading have not been verified in this environment. A public server has not been deployed. Test on all participating phones before using at an actual event.
