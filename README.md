# Tag & Seek v4.0 — native Android outdoor multiplayer game

**Android 8+ · 2–32 teams or individual players · FastAPI server.** This release is configured for the existing API at https://tag-seek-api.onrender.com. It is not compatible with v3 servers or clients.

## Update your existing GitHub and Render deployment

1. Extract the archive. Copy the contents of the `tag-seek-v4` directory into your existing repository root (the directory with `android/`, `backend/`, `render.yaml` and your existing `.git/`). Keep `.git/` and do not initialize another repository. Remove obsolete APKs if you no longer want to retain them.
2. Review and push the source:

```sh
git status
git add android backend render.yaml README.md .gitignore
git commit -m "Tag and Seek v4: timed games, voting, configurable scoring and tokens"
git push origin main
```

3. Redeploy the existing Render service. Its settings remain Python, root directory `backend`, build `pip install -r requirements.txt`, start `uvicorn main:app --host 0.0.0.0 --port $PORT --workers 1`, health check `/health`. Keep **one instance and worker**.
4. Verify https://tag-seek-api.onrender.com/health returns:

```json
{"ok":true,"game":"Tag & Seek","version":4}
```

5. Install the included v4 APK on every phone. If you have the previously supplied test-signed v3 APK installed, uninstall it before installing v4; the builds have different signing keys. For future releases, use a stable signing key that you control, stored securely outside the source repository.
6. Open the Android app. No server URL entry is needed. It checks the fixed endpoint and retries its health check automatically while disconnected. If the server is waking from sleep, it displays that it may still be starting. If the backend is online but not v4, it tells you to upgrade it. A connection error can also be caused by connectivity, not necessarily a cold start.

**This archive does not deploy the hosted server.** You must push and redeploy your repository. All active game data is currently in memory; redeployments, free-tier restarts or process crashes reset every lobby. Long games should use reliable hosting; the server does not yet have durable storage. The server supports end times up to seven days from room creation, and expired rooms are removed. A room that finishes is retained for 12 hours.

## Lobby configuration

- Choose Tag or Hide & Seek, 2–32 slots, number of runners/hiders and seekers, manual or randomized starting roles. Each slot uses one phone and a distinct name.
- Select a game end **date and time** using Android's date/time pickers. Dates are converted to epoch timestamps on each device; the server uses its own clock to enforce them. Each phone displays dates in its local time zone.
- Initial grace/head start is selectable with hour, minute and second wheels, from zero to 24 hours. The same grace duration applies to new Tag runners.
- Choose any combination of scoring rules (below).
- Tag: choose each team's own goal anywhere on the world map, and whether seekers can see other seekers.
- Hide & Seek: choose a centre, initial radius, optional shrink stages, out-of-zone timers and caught-hider rule.
- Optional initial tokens, custom challenge definitions and a custom shop catalogue; both catalogues start empty.

Share the private lobby code and have every slot join. Enable precise location on each phone. The host can start only once everyone has a recent, accurate GPS fix. Starting too late, such that initial grace would overlap a scheduled stage or the end of the game, is rejected; create a new lobby with revised times if needed.

## Photo catches and scoring

In both game modes, an eligible seeker chooses a target, photographs the consenting participant in person, previews and submits. The server checks role versions, head start, fresh GPS, the 150 m proximity limit, and photo format. One claim per involved team may be pending; independent pairs can claim simultaneously.

All joined teams (including eliminated teams) can open **Photos** and view pending evidence. The submitting seeker is automatically recorded as approving. Every other team has one vote.

- **Any rejection** immediately cancels the claim. No catch or points awarded.
- If all teams approve, the claim resolves immediately.
- Exactly **five minutes** from submission, unanswered votes default to approvals and the claim resolves automatically if no rejection occurred.
- Votes cannot be changed after they are cast. A resolved claim is not counted twice. Photos are deleted from server memory when resolved, and are only fetched by authenticated participants while pending. They are re-encoded as small JPEGs to strip metadata.
- No new claim may be submitted during any grace period or after the game ends. A valid claim submitted before a grace period or game end retains its existing review window. In Tag, a runner with a pending claim cannot trigger a finish until that claim is resolved.
- If the game end (or an unrelated Tag runner's successful arrival) occurs during review, the game enters a review-only ending state. Movement scoring and distance snapshots freeze at the game end, but earlier valid catches may still award catch points until their reviews resolve.

The **Scores** tab separates score components and displays cumulative runner/hider time and catch count. Points are optional and independently configurable:

| Source | Calculation |
|---|---|
| Catch | Host-selected points per accepted photo. Catch count is still tracked if scoring is disabled. |
| Runner/hider duration | Host-selected points per completed duration interval, summed over all active-role stints, including grace. Partial intervals are not rounded up. |
| Distance remaining (Tag only) | Max(0, configured maximum points − ceil(remaining straight-line metres / configured interval metres) × configured points deduction). Calculated from the latest accurate, fresh GPS position when play ends, including all teams. Missing/stale fix earns zero distance points. |

Example: a maximum of 100 points, interval of 100 m and deduction of 1 point = 94 points at 550 m remaining. A GPS fix at the exact goal earns the configured maximum. The formula uses straight-line distance, not transport or walking route distance.

## Tag

- Seekers see each unprotected runner's latest fresh coordinates. If the host enables seeker visibility, seekers also see other seekers. Runners see neither.
- Confirmed catches swap only the finder and the tagged runner's roles. The new runner receives their own grace period and is not visible to seekers during it. Other runners continue to play uninterrupted. The global initial grace period prohibits catches.
- The first active runner reaching their own finish within 100 m with accurate GPS wins, even during grace. If an end time is reached without a destination win, the highest score wins if at least one scoring rule is enabled (ties share victory); with no scoring rules enabled, the game ends without a winner.
- Scores are still displayed if someone wins by reaching their destination first.

## Hide & Seek

Choose the centre and initial circle radius, then add any number of scheduled shrink stages (maximum 32). Each stage has its own date/time, a smaller target radius, and grace duration from zero to 24 hours. Stages are chronological and cannot overlap; every stage must finish before the game ends.

Example:
- Game starts at 10:00 with 15 minutes initial grace and radius 1,000 m.
- 11:00 stage starts, radius shrinks linearly to 700 m over a 10-minute grace.
- 12:00 stage starts, radius shrinks linearly to 400 m over a 20-minute grace.
- From 11:00–11:10 and 12:00–12:20, no new catches or out-of-zone penalties are allowed. A zero-length stage is an instantaneous shrink.
- The radius stays constant between stages. Remaining grace and next stage are shown on the Game tab.

Hiders are normally hidden. When a hider remains outside the current zone continuously, using accurate/fresh GPS:
- After configurable **X seconds**, they are revealed on the map to everyone.
- After configurable **Y seconds** (strictly greater than X, measured from the first outside fix), they are eliminated or converted into a seeker according to the host's caught-hider rule, with no catch points for anyone.
- Returning inside, a new shrink-stage grace or losing fresh GPS resets the outside timer. A pending catch takes precedence until its five-minute review is resolved; a revealed hider can still remain visible until that claim resolves. An accuracy buffer of up to 50 m reduces GPS edge jitter.
- A caught hider is eliminated or converted according to the host rule. Converted hiders may catch others and earn catch points if enabled.
- All hiders caught/removed: current seekers win. At the game deadline, hiders with a fresh accurate GPS fix inside the final zone (accuracy buffer included) survive and win; other hiders are removed. Existing pending claims are reviewed before the final outcome. The Scores tab shows the separate configurable point totals.

## Tokens, shop and challenges

The **Tokens** tab includes the starting balance, shop, purchased inventory, sent/received bonuses and curses, challenge submissions and host approval controls. Tokens are separate from points.

- No stock bonuses, curses or challenges are included. A host may optionally add up to 24 custom items and 24 custom challenges when configuring the lobby.
- Each item has a name, kind (`bonus` or `curse`), a type key (letters/numbers/underscore/hyphen), rules/instructions and token price.
- A player buys an item, which enters their own inventory. They choose another active team as recipient, sending the instructions and consuming the item. The server checks inventory and balance under its state lock and logs the delivery for sender and recipient.
- Each challenge has a name, type key, instructions, and token reward. Players may submit a text explanation of completion; only the host can approve or reject it. Every challenge can be rewarded once per team; rejected submissions can be retried.
- Custom content is **manual** in this version. Type keys/definitions are designed to support distinct server-side handlers in future releases, but no automatic bonus/curses effects or challenge-specific validators are included. The app does not yet enforce a transport unlock, create a photo/video challenge verifier, or alter live location permissions based on a custom item. Participants follow custom instructions by agreement. The host can review their own submissions, so agree on fair play.

## Android and backend development

- Java native Android, API 26 minimum, target API 34, compile API 35. Bundled Leaflet/OpenStreetMap map; tiles require internet. Open `android/` in Android Studio (JDK 17+, Android SDK 35). Build using Gradle/Android Studio, with your own stable signing key.
- Backend FastAPI/Pillow/uvicorn, in-memory state, single worker. Clients poll during play with a location foreground service. Photos are fetched separately from game state, not persisted in shared preferences. State responses only include authorized location data for the current role.
- Local development: `cd backend`, `python -m venv .venv`, activate it, `pip install -r requirements-dev.txt`, run `python -m uvicorn main:app --host 0.0.0.0 --port 8000 --workers 1`. Change `Api.DEFAULT_BASE` in the Android source for a local development build and use a trusted network; the supplied APK uses the production URL. Do not expose unencrypted HTTP publicly.
- Test: `cd backend && python -m unittest -v`. The 17 automated tests exercise role counts, 24-hour grace, validation, unanimous/timeout/rejected photos, private role maps, Tag swaps and wins, configurable scores, stage grace, outside penalties, deadline review, shop inventory, tokens, challenge review, and cancellation.

## Safety, privacy and limitations

Only track consenting players. Everyone in the lobby can view pending catch photos; tell all participants before the event. Photograph only consenting game participants, avoid bystanders, and never enter unsafe roads or restricted areas. GPS and photo review are fair-play checks, not anti-cheat guarantees. Stop tracking at any time using the in-game button or persistent service notification. Inactive/eliminated teams can still open the app to review photos and see scores. Android background restrictions can suspend GPS, and real-device operation depends on permissions, battery settings and connectivity. Local testing must cover camera capture, voting, scheduled timers, GPS during lock screen, actual notifications and all device permissions. Map requests may disclose the approximate viewed area to OpenStreetMap's tile provider. The backend stores latest locations in memory and clears them after finish/cancellation; no location histories are stored. No request-body logging should be enabled.

The APK is built and its signature verified, but no physical Android device was available for installation/UI/GPS/camera tests. The public server has not been updated by this release. Use this as a playtest build, not a production-ready public service.
