# Pixelbound 0.1.0

Android 8 or newer • FastAPI • 2–32 teams • one phone per player

## Tag map controls

Use the crosshair to fit the map to all markers. The pin opens your own finish in Google Maps. The exit icon at the top right asks for confirmation before leaving.

In Tag, enable **Show all team destinations** or set `"share_destinations": true` in a preset to show every team's finish to everyone in the room. Finish flags use team colours. By default, each team sees only its own destination. Sharing finishes does not change live player visibility.

## Install and deploy

1. Finish any games and save reports first. The server stores games and evidence in memory. A restart, sleep-related process loss or redeploy can clear all rooms.
2. Copy the contents of this folder over your existing repository root. Keep your Git history. Push the changed backend, Android sources, presets, README and render.yaml to the linked branch. The APK is distributed separately.
3. Render needs the actual backend changes, including cards.csv, cards.py, report.py, fonts and requirements.txt. The existing Blueprint can stay the same. In the web service's Deploys page verify the correct commit, or use Manual Deploy → Deploy latest commit. Keep a single instance with one worker and root directory backend. Build with `pip install -r requirements.txt` and start with `uvicorn main:app --host 0.0.0.0 --port $PORT --workers 1`.
4. Check https://tag-seek-api.onrender.com/health for API version 5 and release 0.1.0. Deploy the new server before creating rooms with per-minute ticket rates. The app checks compatibility every eight seconds on the home screen and again before creation or joining. It does not install updates.
5. The Warnings APK uses Android version code 14 and the same test key as the Inventory build. Install it on every phone. For ongoing updates, build with your own stable signing key. Keep it outside the repository. Open android/ in Android Studio with JDK 17, Android SDK 35 and Gradle 8.9. The project does not include a Gradle wrapper. To change the server, edit Api.DEFAULT_BASE and rebuild.

## Host a game

Choose Create a lobby. Configure Tag or Hide & Seek, or use Import lobby from JSON. After choosing team counts, use the Game, Teams, Scoring, Transport, Cards and Tokens tabs. Hide & Seek adds Zone. Your entries stay in place as you switch tabs. Finish on Tokens to create the lobby. Check your player name. The creator joins team one. Give the code only to trusted players. Anyone with the code can join any team before start, including the host team. All members of team one can start the game. Challenge submissions immediately award tokens once per team. Older presets with host_approval are accepted and the setting is ignored. The activity log defaults to private.

Players enter their own names after finding a lobby. Multiple players can choose an occupied team. A star marks the first active member, whose position represents the whole team. Each phone needs precise GPS and a recent fix before starting. Allow notification permission. Keep data available and check background operation before a long game. No GPS pause control is offered. System controls can still stop location access.

A server check runs every five seconds and on state requests. After ten minutes without a valid fix, the player is marked offline. The match clock and normal scoring continue. Reopen the app on the same phone with the saved session and enable GPS if needed. A fresh fix restores participation automatically while the team is still in play. Clearing app data or losing the server room prevents recovery. Fixes must be recent and have reported accuracy within 100 m. For the 20 m teammate rule, both phones must have recent fixes within 20 m reported accuracy. The separated player receives a private warning on detection and a final warning with one minute left. Continuous separation over five minutes eliminates the member. Returning or losing reliable proximity measurements resets the separation timer. GPS drift can still cause errors. The next active teammate takes over if the leader is lost. No active members means the team is out. When no opposition remains, remaining active teams win. Leave game permanently withdraws the player. A team that loses its last player is eliminated.

## Play and verify

- Tag runners win by reaching their own finish within 20 m. A confirmed catch swaps roles and gives the new runner grace. Seekers see eligible runner locations. At timeout, enabled scoring rules determine the highest total. Ties share victory. Distance points use the last fresh position and deduct a configured amount for each started interval remaining, down to zero.
- Hide & Seek hiders stay in a shrinking zone. The host chooses reveal and removal times and elimination or conversion. Surviving hiders need a fresh in-zone position at the deadline.
- Catch photos require fresh team locations within 150 m. In both modes only eligible players on other teams, including the photographed team, can approve or reject a catch. The server applies the first valid decision and automatically approves after five minutes without a response. Each phone closes resolved reviews and drops queued ones on its next sync. Catch reviews, card notices, offers and player status popups open one at a time in server order. Eligible reviewers must vote or wait for resolution before the next popup. Everyone on the submitting team can acknowledge the pending photo and continue. Notifications depend on Android permissions, network and service availability. Outstanding catches can delay final results.
- All active members can spend the shared token balance and use shared inventory. Only standard transport tickets can be purchased directly. A challenge can include up to 500 characters of answers and one optional image. Use only evidence that everyone involved agrees to share.
- The folder icons open gameplay, scores, Updates, Shop and Inventory. Tap the latest update to expand the history. When enabled, the activity log appears below Updates. Card history is private to the teams involved even with public logs enabled. Public mode adds a shared activity log. General game announcements, elimination alerts and the Updates evidence feed always reach everyone. All members can inspect challenge answers, images and catch decisions. The activity log keeps the last 500 events. Evidence is stored separately, up to 2,000 submissions per room and 64 MB encoded images across the server.
- When finished, choose Save printable PDF before leaving. Choose a file location and open the saved A4 report to print it. It includes team rosters, scores, tokens, decisions, photos, answers and UTC times. Rejected, void and unresolved entries are marked separately. No GPS trail is included. Rooms normally expire 12 hours after finish. Saved copies remain with their recipients.

## JSON presets

Copy either file in presets/ to the phone. The examples use illustrative Gozo coordinates. Check boundaries and finish locations before play. Import displays a summary before creating the room. Edit the JSON file to customise it.

- Use duration_seconds for a reusable schedule measured from import. Zone stages use after_seconds with this option. For fixed schedules use ends_at and stage at in Unix milliseconds. The game must end within seven days and after the last grace period.
- Team colour is a unique zero-based index 0–31, corresponding to swatches 1–32. Omit colour for automatic assignment. The initial_active list gives zero-based runner or hider team indices. Omit the list to randomise. active_count plus seeker_count must match the team count.
- Use up to 24 challenges. Each type_key accepts letters, digits, hyphens and underscores. Legacy items arrays are accepted for preset compatibility and ignored. Challenges have a reward. Only Tag supports distance scoring.
- See backend/main.py CreateRoom and its nested models for all accepted fields and bounds. The Android importer translates relative times before sending the request. Unknown configuration fields are rejected.

## Verify locally

From backend/ in a clean Python 3.12 virtual environment run `python -m pip install -r requirements-dev.txt` and `python -m unittest -v`. The presets test expects the adjacent presets directory. Run the server locally with `uvicorn main:app --workers 1`.

Before the first outing, try three devices across two teams. Check the same team balance on both phones, leader-only map location, GPS service while locked, a rejected catch, immediate challenge rewards, reconnecting after GPS loss and PDF export. Use a short test lobby with a deadline longer than the head start. Keep a copy of the report before closing the session.

## Transport tickets and movement review

On Transport, check the standard modes available in the shop. Set a rate for each enabled mode from 0 to 100000 tokens per minute with up to two decimals. A zero rate is free. The default rates are 0.15 for bus, tram and metro, and 0.30 for train. In a preset, use `"ticket_rates": {"bus": 0.15, "metro": 0.25}` for bus and metro only. Omit a mode to disable it or use `"ticket_rates": {}` to disable standard tickets entirely. Golden Tickets retain access to all six modes. Legacy presets without ticket_rates retain the original 30-minute ticket_prices behaviour. Do not mix the two settings.

In Shop, choose 10, 20 or 30 minutes for a bus. The 20-minute fare gets 10% off and the 30-minute fare gets 15% off before token rounding. For other standard modes enter 1 to 10080 whole minutes. The team pays at purchase. The server multiplies minutes by the rate, applies any Inflation surcharge and rounds the total up to the nearest whole token. For example, 15 minutes at 0.15 costs 3 tokens. A changed price requires a fresh confirmation. Each unused ticket retains its purchased duration. Activate it in Inventory when boarding. Switching modes does not pause a running timer. Expiry returns the selected mode to walking. An active transport selection defers the ten-minute offline check until the team switches to walking or the ticket expires. Eligible Tag seekers see a last-known marker when a travelling runner loses GPS. Only fresh positions can be used for catches.

Scores and map labels show movement for your team and teams visible to you. The server compares the GPS leader's positions at least 15 seconds apart. A ticket identifies the selected transport. It cannot prove which vehicle a player is using. The team can be stationary on a bus or train. Checking means there is no clear movement reading yet. After 45 seconds without fresh GPS the app shows signal loss. Reconnecting starts a fresh movement sample without charging for another ticket. Ticket clocks keep running.

Only the host can review movement flags in Updates. The host can also receive Android notifications while tracking is active and notifications are allowed. The server checks the GPS leader's displacement over three consecutive 15 to 35 second intervals, subtracting both reported accuracy radii. Review thresholds in km/h are 25 walking, 95 tram, 125 bus, 150 metro, 400 train, 160 car and 100 ferry. Gaps, fixes worse than 30 m and jumps above 550 km/h break the sequence. Flags have a five-minute cooldown per team and mode. The room retains the latest 100 flags. Speed cannot identify a vehicle or prove a violation. No automatic penalties apply.

## Team cards

In lobby setup open Cards and switch between Bonuses, Curses and Tasks. Each list has individual checkboxes and Select all / Clear all buttons. The server supplies the catalogue via `/health?catalog=true`. Players only see settings relevant to the chosen mode. Use `"disabled_cards": ["Ghost Mode", "Inflation II", "The Alphabet"]` in presets to omit specific names. By default all eligible cards are enabled. Disabling all tasks also removes Herculean Task. Trojan Horse requires another eligible curse. Disabled cards cannot be drawn, activated, sent or selected by another card.

Set `spin_price` and `draw_price` in a preset or room setup (1 to 100000 tokens each, default 5). The server chooses the spin category with a 50% chance of a bonus and 50% chance of a curse, then picks a rarity within that category. Spins and draws use relative weights of Common 55, Rare 25, Epic 15 and Legendary 5. Only available tiers count. Cards within each tier are equally likely. If no curses are eligible, a spin awards a bonus. Without an eligible Epic or Legendary prize other than Lucky Spin, spinning and Lucky Spin are unavailable. Lucky Spin uses the same odds twice. A draw picks twice from the combined pool without replacement. Both cards can be bonuses or both can be curses. Fewer than two eligible cards disables drawing. Unavailable actions cost nothing. All members share the balance, inventory and pending choice. An outstanding offer survives reconnects while the room exists. Only one teammate can claim it.

- Spin awards an Epic or Legendary bonus or immediately curses your team. Lucky Spin costs no extra tokens. It offers two independent spins, so duplicates are possible. Only the chosen outcome applies.
- Draw gives two distinct choices from Common through Epic bonuses and all ordinary curse rarities. The cards flip face up. Choose one to continue. Teams hold up to five playable cards. When full, replace any playable card with the new one or pass without a refund. Discard individual copies in Inventory. Duplicates count separately. Automatic Curse Shield and Quick Escape cards are exempt. Each player must acknowledge visible incoming curses. A drawn curse can only target another active team. Roles in the CSV refer to the recipient. Inside Information is used by a runner who chooses an active seeker to watch.
- Curse Shield and Quick Escape arm automatically when acquired. One shield blocks one curse, including a spin curse. Quick Escape adds 50% to the next runner head start. Borrowed Time applies to the current out-of-zone episode. Ghost Mode hides a marker but does not stop GPS or prevent a valid catch.
- Golden Ticket unlocks all transport modes including car and ferry for 60 minutes. It automatically shows as Golden Ticket throughout the hour. Existing standard timers continue.

### Extending the catalogue

Edit `backend/cards.csv` in UTF-8 and restart the backend between games. Keep the six headers and use unique names. Types are Bonus, Curse and Task Curse. Role values are Any, Unavailable, Seeker, Runner (Tag) or Hider (Hide & Seek). Rarities are Common, Uncommon, Rare, Epic and Legendary. Use Unassigned for task curses. Whitespace around fields is trimmed.

New instruction-only cards require only a CSV row. To automate a new rule, add its handler in `backend/cards.py` and the relevant gameplay check in `backend/main.py`. Names identify handlers. Task Curse entries are excluded from both pools. Herculean Task selects one eligible Task Curse at random when it lands. This parent card is excluded where no eligible task exists.

The catalogue contains 10 bonuses, 16 curses and 9 task curses. Effects use server time.

### Curse rules

- Spin costs are deducted before balance effects. Inflation applies to the next successful ticket purchase, oldest first, and rounds the price up. Percentage losses and rewards round down. Hostile Takeover removes 80% of the original balance and credits the sender 50% of that same balance. Self-inflicted losses have no payout.
- Locked Wallet prevents paid transactions. Power Outage prevents voluntary card use. Timers and automatic effects continue. These Boots Were Made for Walking blocks new ticket purchases and leaves held tickets available.
- Cleanse removes a selected active curse or the oldest active curse including hidden effects. Instant losses cannot be undone. Each hidden Trojan Horse triggers once on the next bonus acquisition, applying a random eligible ordinary curse.
- Frozen starts for the whole team when the first teammate confirms everyone has stopped safely. Other phones show the shared deadline on their next sync. Acknowledging again never restarts it. Reliable GPS movement during the timer warns the host at most once per minute per curse. Signal gaps reset the movement sample. No penalty is applied automatically. Herculean Task disables transport, including Golden Ticket use, until the team confirms completion or removes the task with Cleanse. Get off at the next safe stop. Record task media separately and keep it for review. The app does not verify task completion or upload task videos.
- Say Cheese opens an image picker. Submit within three minutes. Only teams that were seekers when the image was shared and still have the seeker role can fetch it. Images are excluded from public updates and PDF reports and cleared at match end. Missing the deadline records a missed request without an additional penalty.
- Signal Lost hides opponents even under Radar Pulse. Wanted shares fresh positions with seekers for 60 seconds. Tick Tock sends a one-time compass quarter relative to the zone centre when a fresh position is available.
