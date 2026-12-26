# Tag & Seek 5.0

Android 8 or newer • FastAPI • 2–32 teams • one phone per player

## Install and deploy

1. Finish any games and save reports first. The server stores games and evidence in memory. A restart, sleep-related process loss or redeploy can clear all rooms.
2. Copy the contents of this folder over your existing repository root. Keep your Git history. Push the changed backend, Android sources, presets, README and render.yaml to the linked branch. The APK is distributed separately.
3. Render needs the actual backend changes, including report.py, fonts and requirements.txt. The existing Blueprint can stay the same. In the web service's Deploys page verify the correct commit, or use Manual Deploy → Deploy latest commit. Keep a single instance with one worker and root directory backend. Build with `pip install -r requirements.txt` and start with `uvicorn main:app --host 0.0.0.0 --port $PORT --workers 1`.
4. Check https://tag-seek-api.onrender.com/health for version 5. The app checks compatibility every eight seconds on the home screen and again before creation or joining. It does not install updates.
5. The supplied APK is test-signed with a new key. Uninstall the previous test build first. Install v5 on every phone. For ongoing updates, build with your own stable signing key. Keep it outside the repository. Open android/ in Android Studio with JDK 17, Android SDK 35 and Gradle 8.9. The project does not include a Gradle wrapper. To change the server, edit Api.DEFAULT_BASE and rebuild.

## Host a game

Choose Create a lobby. Configure Tag or Hide & Seek, or use Import lobby from JSON. Check your player name. The creator joins team one. Give the code only to trusted players. Anyone with the code can join any team before start, including the host team. All members of team one can start and review challenges. Host approval defaults to on. When disabled, challenges immediately award tokens once per team. Rejected challenges can be resubmitted. The activity log defaults to private.

Players enter their own names after finding a lobby. Multiple players can choose an occupied team. A star marks the first active member, whose position represents the whole team. Each phone needs precise GPS and a recent fix before starting. Allow notification permission. Keep data available and check background operation before a long game. No GPS pause control is offered. System controls can still stop location access.

A server check runs every five seconds and on state requests. After ten minutes without a valid fix, the individual is out, including during grace. Fixes must be recent and have reported accuracy within 100 m. For the 20 m teammate rule, both phones must have recent fixes within 20 m reported accuracy. Continuous separation over five minutes eliminates the member. Returning or losing reliable proximity measurements resets the separation timer. GPS drift can still cause errors. The next active teammate takes over if the leader is lost. No active members means the team is out. When no opposition remains, remaining active teams win. Leaving voluntarily as the last member of an active team still cancels the game.

## Play and verify

- Tag runners win by reaching their own finish within 100 m. A confirmed catch swaps roles and gives the new runner grace. Seekers see eligible runner locations. At timeout, enabled scoring rules determine the highest total. Ties share victory. Distance points use the last fresh position and deduct a configured amount for each started interval remaining, down to zero.
- Hide & Seek hiders stay in a shrinking zone. The host chooses reveal and removal times and elimination or conversion. Surviving hiders need a fresh in-zone position at the deadline.
- Catch photos require fresh team locations within 150 m. The submitter approves automatically. Each other participant can vote independently. One rejection cancels the catch. Unanimity accepts early, otherwise unresolved catches auto-approve after five minutes. A pending review appears as a popup when the app is in the foreground. Notifications depend on Android permissions, network and service availability. Reopen Updates to review later. Outstanding catches can delay final results.
- All active members can spend the shared token balance and use shared inventory. Item effects are instructions for players to follow manually. A challenge can include up to 500 characters of answers and one optional image. Use only evidence that everyone involved agrees to share.
- The folder icons open gameplay, scores, Updates, tokens and optionally Logs. In private mode, item transactions appear only to involved teams. Public mode adds a shared activity log. General game announcements, elimination alerts and the Updates evidence feed always reach everyone. All members can inspect challenge answers, images and catch decisions. The activity log keeps the last 500 events. Evidence is stored separately, up to 2,000 submissions per room and 64 MB encoded images across the server.
- When finished, choose Save printable PDF before leaving. Choose a file location and open the saved A4 report to print it. It includes team rosters, scores, tokens, decisions, photos, answers and UTC times. Rejected, void and unresolved entries are marked separately. No GPS trail is included. Rooms normally expire 12 hours after finish. Saved copies remain with their recipients.

## JSON presets

Copy either file in presets/ to the phone. The examples use illustrative Gozo coordinates. Check boundaries and finish locations before play. Import displays a summary before creating the room. Edit the JSON file to customise it.

- Use duration_seconds for a reusable schedule measured from import. Zone stages use after_seconds with this option. For fixed schedules use ends_at and stage at in Unix milliseconds. The game must end within seven days and after the last grace period.
- Team colour is a unique zero-based index 0–31, corresponding to swatches 1–32. Omit colour for automatic assignment. The initial_active list gives zero-based runner or hider team indices. Omit the list to randomise. active_count plus seeker_count must match the team count.
- Use up to 24 items and 24 challenges. Each type_key accepts letters, digits, hyphens and underscores. Items have a bonus or curse kind and cost. Challenges have a reward. Only Tag supports distance scoring.
- See backend/main.py CreateRoom and its nested models for all accepted fields and bounds. The Android importer translates relative times before sending the request. Unknown configuration fields are rejected.

## Verify locally

From backend/ in a clean Python 3.12 virtual environment run `python -m pip install -r requirements-dev.txt` and `python -m unittest -v`. The presets test expects the adjacent presets directory. Run the server locally with `uvicorn main:app --workers 1`.

Before the first outing, try three devices across two teams. Check the same team balance on both phones, leader-only map location, GPS service while locked, a rejected catch, challenge photo approval and PDF export. Use a short test lobby with a deadline longer than the head start. Keep a copy of the report before closing the session.
