"""Pixelbound v5 — scheduled multiplayer games with catch voting and a token economy."""

from __future__ import annotations

import cards
import asyncio
import base64
import binascii
import io
import math
import secrets
import time
from contextlib import asynccontextmanager, suppress
from decimal import Decimal
from threading import RLock
from typing import Annotated, Literal

from PIL import Image, UnidentifiedImageError
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

LOCK = RLock()
ROOMS: dict[str, dict] = {}
MAX_TEAMS = 32
DAY = 86_400_000
FRESH_MS = 45_000
MAX_ACCURACY = 100.0
CATCH_RADIUS = 150.0
WIN_RADIUS = 20.0
PHOTO_MAX_BYTES = 225_000
PHOTO_TIMEOUT_MS = 300_000
PHOTO_BUDGET = 12_000_000
AUTH = Annotated[str | None, Header()]


def now() -> int:
    return int(time.time() * 1000)


def fail(status, message):
    raise HTTPException(status, message)


def prune_expired(current):
    for code, room in list(ROOMS.items()):
        if current > room["expires_at"]:
            del ROOMS[code]


@asynccontextmanager
async def lifespan(_app):
    async def sweep():
        while True:
            await asyncio.sleep(5)
            with LOCK:
                current = now()
                prune_expired(current)
                for room in ROOMS.values():
                    advance(room, current)

    task = asyncio.create_task(sweep())
    try:
        yield
    finally:
        task.cancel()
        with suppress(asyncio.CancelledError):
            await task


app = FastAPI(title="Pixelbound", version="0.1.0", lifespan=lifespan)


def random_code():
    return "".join(secrets.choice("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") for _ in range(8))


def distance(lat1, lon1, lat2, lon2):
    a, b = math.radians(lat1), math.radians(lat2)
    x = (
        math.sin((b - a) / 2) ** 2
        + math.cos(a) * math.cos(b) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    )
    return 6371000 * 2 * math.asin(min(1, math.sqrt(x)))


class ConfigModel(BaseModel):
    model_config = {"extra": "forbid"}


class TeamConfig(ConfigModel):
    colour: int | None = Field(default=None, ge=0, le=31)
    name: str = Field(min_length=1, max_length=24)
    destination: str | None = Field(default=None, max_length=80)
    lat: float | None = Field(default=None, ge=-85, le=85, allow_inf_nan=False)
    lon: float | None = Field(default=None, ge=-180, le=180, allow_inf_nan=False)


class StageConfig(ConfigModel):
    at: int = Field(gt=0)
    radius_m: int = Field(ge=50, le=50000)
    grace_seconds: int = Field(ge=0, le=86400)


class ZoneConfig(ConfigModel):
    lat: float = Field(ge=-85, le=85, allow_inf_nan=False)
    lon: float = Field(ge=-180, le=180, allow_inf_nan=False)
    start_radius_m: int = Field(default=1500, ge=100, le=50000)
    stages: list[StageConfig] = Field(default_factory=list, max_length=32)
    reveal_seconds: int = Field(default=30, ge=0, le=86400)
    remove_seconds: int = Field(default=120, ge=1, le=86400)


class ScoreConfig(ConfigModel):
    catch_enabled: bool = True
    catch_points: int = Field(default=1, ge=1, le=10000)
    time_enabled: bool = False
    time_points: int = Field(default=1, ge=1, le=10000)
    time_interval_seconds: int = Field(default=60, ge=1, le=86400)
    distance_enabled: bool = False
    distance_max_points: int = Field(default=100, ge=1, le=1000000)
    distance_step_m: int = Field(default=100, ge=1, le=100000)
    distance_deduction: int = Field(default=1, ge=1, le=10000)


class ItemConfig(ConfigModel):
    name: str = Field(min_length=1, max_length=48)
    kind: Literal["bonus", "curse"]
    type_key: str = Field(min_length=1, max_length=48, pattern=r"^[a-zA-Z0-9_-]+$")
    description: str = Field(min_length=1, max_length=280)
    cost: int = Field(ge=1, le=100000)


class ChallengeConfig(ConfigModel):
    name: str = Field(min_length=1, max_length=48)
    type_key: str = Field(min_length=1, max_length=48, pattern=r"^[a-zA-Z0-9_-]+$")
    description: str = Field(min_length=1, max_length=280)
    reward: int = Field(ge=1, le=100000)


class TicketPrices(ConfigModel):
    bus: int = Field(default=5, ge=0, le=100000)
    tram: int = Field(default=5, ge=0, le=100000)
    metro: int = Field(default=5, ge=0, le=100000)
    train: int = Field(default=10, ge=0, le=100000)


StandardMode = Literal["bus", "metro", "tram", "train"]
MinuteRate = Annotated[Decimal, Field(ge=0, le=100000, decimal_places=2)]
MAX_TICKET_MINUTES = 7 * 24 * 60


class TicketAction(ConfigModel):
    minutes: int | None = Field(default=None, ge=1, le=MAX_TICKET_MINUTES, strict=True)
    quoted_price: int | None = Field(default=None, ge=0)
    mode: Literal["bus", "tram", "metro", "train", "walk", "car", "ferry"]
    action: Literal["buy", "activate", "select"]


class CreateRoom(ConfigModel):
    # Accept legacy presets. Challenge rewards are always immediate.
    host_approval: bool = Field(default=False, deprecated=True)
    public_logs: bool = False
    player: str = Field(default="Host", min_length=1, max_length=24)
    mode: Literal["tag", "hide"]
    teams: list[TeamConfig] = Field(min_length=2, max_length=MAX_TEAMS)
    active_count: int = Field(ge=1, le=MAX_TEAMS - 1)
    seeker_count: int = Field(ge=1, le=MAX_TEAMS - 1)
    initial_active: list[int] | None = Field(default=None, max_length=MAX_TEAMS)
    hide_action: Literal["eliminate", "convert"] = "eliminate"
    head_start_seconds: int = Field(default=300, ge=0, le=86400)
    ends_at: int = Field(gt=0)
    seekers_visible: bool = False
    share_destinations: bool = False
    zone: ZoneConfig | None = None
    scoring: ScoreConfig = Field(default_factory=ScoreConfig)
    disabled_cards: set[str] = Field(default_factory=set)
    spin_price: int = Field(default=5, ge=1, le=100000)
    draw_price: int = Field(default=5, ge=1, le=100000)
    # Legacy presets use a flat price for a 30-minute ticket.
    ticket_prices: TicketPrices = Field(default_factory=TicketPrices)
    ticket_rates: dict[StandardMode, MinuteRate] | None = None
    starting_tokens: int = Field(default=0, ge=0, le=100000)
    items: list[ItemConfig] = Field(default_factory=list, max_length=24)
    challenges: list[ChallengeConfig] = Field(default_factory=list, max_length=24)


class JoinRoom(BaseModel):
    player: str | None = Field(default=None, min_length=1, max_length=24)
    team: int = Field(ge=0, le=MAX_TEAMS - 1)


class Position(BaseModel):
    lat: float = Field(ge=-90, le=90, allow_inf_nan=False)
    lon: float = Field(ge=-180, le=180, allow_inf_nan=False)
    accuracy: float = Field(gt=0, le=10000, allow_inf_nan=False)
    captured_at: int = Field(ge=0)
    role_epoch: int = Field(ge=0)


class PhotoCatch(BaseModel):
    target: int = Field(ge=0, le=MAX_TEAMS - 1)
    seeker_epoch: int = Field(ge=1)
    target_epoch: int = Field(ge=1)
    photo: str = Field(min_length=16, max_length=300000)
    captured_at: int = Field(ge=0)


class CatchDecision(BaseModel):
    id: str = Field(min_length=8, max_length=40)
    accept: bool


class Draw(ConfigModel):
    method: Literal["spin", "draw"]


class Discard(ConfigModel):
    name: str


class Pick(ConfigModel):
    replace: str | None = None
    decline: bool = False
    offer: str
    slot: int = Field(ge=0, le=1)


class CurseAction(ConfigModel):
    uid: str
    action: Literal["start", "complete", "photo"]
    photo: str | None = Field(default=None, max_length=300000)


class UseCard(ConfigModel):
    curse_id: str | None = None
    name: str
    target: int = Field(ge=0, le=MAX_TEAMS - 1)


class ChallengeSubmit(BaseModel):
    photo: str | None = Field(default=None, max_length=300000)
    challenge: int = Field(ge=0, le=23)
    note: str = Field(default="", max_length=500)


@app.middleware("http")
async def no_cache(request, call_next):
    try:
        if int(request.headers.get("content-length", "0")) > 350000:
            from fastapi.responses import JSONResponse

            return JSONResponse(
                {"detail": "Request too large"},
                status_code=413,
                headers={"Cache-Control": "no-store"},
            )
    except ValueError:
        pass
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    return response


def room_for(code):
    prune_expired(now())
    r = ROOMS.get(code.upper())
    if not r:
        fail(404, "Lobby not found or expired.")
    return r


def authenticate(r, authorization):
    if not authorization or not authorization.startswith("Bearer "):
        fail(401, "Missing team session.")
    token = authorization[7:]
    for i, t in enumerate(r["teams"]):
        for member in t["members"]:
            if secrets.compare_digest(member["token"], token):
                return i, member
    fail(401, "Invalid team session.")


def fresh_position(p, current):
    return bool(
        p
        and 0 <= current - p["updated_at"] <= FRESH_MS
        and -15000 <= current - p["captured_at"] <= FRESH_MS
        and p["accuracy"] <= MAX_ACCURACY
    )


def fresh(t, current):
    p = t["position"]
    return fresh_position(p, current) and p["role_epoch"] == t["epoch"]


def public_position(p):
    return {k: p[k] for k in ("lat", "lon", "accuracy", "updated_at")}


def event(r, text, parties=None):
    entry = {"id": secrets.token_hex(8), "text": text, "time": now(), "order": cards.notice_order(r)}
    r["logs"].append((parties, entry))
    r["logs"] = r["logs"][-500:]
    if not parties or r["public_logs"]:
        r["event"] = entry


def add_member(t, name):
    name = name.strip()
    if not name or any(m["name"].casefold() == name.casefold() for m in t["members"]):
        fail(409, "Choose a distinct name within this team.")
    m = dict(
        name=name,
        token=secrets.token_urlsafe(32),
        id=secrets.token_hex(8),
        offline=False,
        fix=None,
        last=0,
        away=None,
        out=None,
    )
    t["members"].append(m)
    return m


def live(t):
    # Keep disconnected players eligible to reconnect behind teammates with GPS.
    return sorted((m for m in t["members"] if not m["out"]), key=lambda m: m["offline"])


def check_member(m):
    if m["out"]:
        fail(403, "You were eliminated.")


def monitor(r, current, leaving=None):
    changed = False
    for i, t in enumerate(r["teams"]):
        if t["role"] == "eliminated":
            continue
        members = live(t)
        lead = members[0]
        for m in members:
            reason = None
            if m is leaving:
                reason = "left the game"
            elif current - m["last"] >= 600000:
                if transport(t, current) != "walk":
                    # Active travel can pass through tunnels or network dead zones.
                    m["away"] = None
                    continue
                if not m["offline"]:
                    m.update(offline=True, fix=None, away=None)
                    event(r, f"{m['name']} ({t['name']}) offline after 10 minutes without GPS.")
                    r["alerts"].append(r["event"])
                continue
            elif m is not lead and not lead["out"]:
                a, b = lead["fix"], m["fix"]
                if (
                    fresh_position(a, current)
                    and fresh_position(b, current)
                    and max(a["accuracy"], b["accuracy"]) <= 20
                    and abs(a["captured_at"] - b["captured_at"]) <= 45000
                ):
                    if distance(a["lat"], a["lon"], b["lat"], b["lon"]) > 20:
                        if m["away"] is None:
                            m["away"] = current
                            m["separation"] = dict(order=cards.notice_order(r), final=False,
                                                   deadline=current + 300000)
                        elif current - m["away"] > 300000:
                            reason = "more than 20 m from leader for over 5 minutes"
                        elif current - m["away"] >= 240000 and not m["separation"]["final"]:
                            m["separation"].update(order=cards.notice_order(r), final=True)
                    else:
                        m["away"] = None
                else:
                    m["away"] = None
            if reason:
                m.update(out=reason, fix=None, away=None)
                text = f"{m['name']} ({t['name']}) eliminated: {reason}."
                event(r, text)
                r["alerts"].append(r["event"])
                changed = True
        if lead["out"] or lead is not live(t)[0]:
            remaining = live(t)
            if remaining:
                for m in remaining:
                    m["away"] = None
                t["motion"] = None
                t["position"] = t["last_position"] = remaining[0]["fix"]
                t["outside_since"] = None
                event(r, f"{remaining[0]['name']} now leads {t['name']}.")
            else:
                set_role(r, i, "eliminated", current)
                t["last_position"] = None
                for key, c in list(r["pending"].items()):
                    if i in (c["target"], c["submitted_by"]):
                        resolve(c["record"], "void")
                        del r["pending"][key]
    if changed:
        remaining = [
            i for i, t in enumerate(r["teams"]) if live(t) and t["role"] != "eliminated"
        ]
        if (
            len(remaining) <= 1
            or not indices(r, "seeker")
            or not indices(r, active_role(r))
        ):
            finish(r, remaining, "No opposing teams remain.", current)


def record(r, kind, me, m, image, **values):
    if len(r["updates"]) >= 2000:
        fail(409, "This game has reached its evidence limit.")
    if image and sum(room["bytes"] for room in ROOMS.values()) + len(image) > 64000000:
        fail(503, "Evidence storage full.")
    item = dict(
        id=secrets.token_hex(12),
        kind=kind,
        team=me,
        player=m["name"],
        time=now(),
        status="pending",
        image=bool(image),
        **values,
    )
    r["updates"].append(item)
    if image:
        r["images"][item["id"]] = image
        r["bytes"] += len(image)
    return item


def resolve(item, status, by=None):
    item.update(status=status, decided_at=now(), reviewer=by)


def active_role(r):
    return "runner" if r["mode"] == "tag" else "hider"


def indices(r, role):
    return [i for i, t in enumerate(r["teams"]) if t["role"] == role]


def pending_for(r, index):
    return next(
        (p for p in r["pending"].values() if index in (p["submitted_by"], p["target"])),
        None,
    )


def playing_time(r, current):
    return min(current, r["stopped_at"] or r["ends_at"])


def active_ms(r, t, current):
    start = t["active_since"]
    return t["active_ms"] + (
        max(0, playing_time(r, current) - start) if start is not None else 0
    )


def score(r, t, current):
    config = r["scoring"]
    duration = active_ms(r, t, current)
    time_points = (
        (duration // (config["time_interval_seconds"] * 1000)) * config["time_points"]
        if config["time_enabled"]
        else 0
    )
    return {
        "catch": t["catch_points"],
        "time": time_points,
        "distance": t["distance_points"],
        "total": t["catch_points"] + time_points + t["distance_points"],
        "active_seconds": duration // 1000,
    }


def set_role(r, index, role, current, protected_until=0):
    t = r["teams"][index]
    t["motion"] = None
    if role == "runner" and t["inventory"].get("Quick Escape"):
        cards.consume(t, "Quick Escape")
        protected_until = min(r["ends_at"], current + r["head_start_seconds"] * 1500)
        cards.record(r, index, index, cards.DECK["Quick Escape"], current, "Triggered")
    t["curses"] = [c for c in t["curses"] if c[r["mode"]] in ("any", role)]
    for name in list(t["timers"]):
        if cards.DECK[name][r["mode"]] not in ("any", role):
            del t["timers"][name]
    if t["active_since"] is not None:
        t["active_ms"] = active_ms(r, t, current)
    t["active_since"] = playing_time(r, current) if role == active_role(r) else None
    t.update(
        role=role,
        epoch=t["epoch"] + 1,
        position=None,
        protected_until=protected_until,
        outside_since=None,
    )


def distance_scores(r, current):
    if r["mode"] != "tag" or not r["scoring"]["distance_enabled"]:
        return
    c = r["scoring"]
    for t in r["teams"]:
        p = t["last_position"]
        if fresh_position(p, current):
            remaining = distance(p["lat"], p["lon"], t["lat"], t["lon"])
            t["distance_remaining_m"] = round(remaining)
            # Zero remaining earns maximum; each started interval remaining deducts points.
            t["distance_points"] = max(
                0,
                c["distance_max_points"]
                - math.ceil(remaining / c["distance_step_m"]) * c["distance_deduction"],
            )


def clear_game(r):
    r["bytes"] -= sum(len(p["photo"]) for p in r["card_photos"].values())
    r["card_photos"].clear()
    for entry in r["updates"]:
        if entry["status"] == "pending":
            resolve(entry, "unresolved")
    for team in r["teams"]:
        for m in team["members"]:
            m["fix"] = None
    r["pending"].clear()


def finish(r, winners, text, current, timed=False):
    if r["phase"] in ("finished", "cancelled"):
        return
    r["stopped_at"] = r["stopped_at"] or min(current, r["ends_at"])
    if r["mode"] == "tag" and not r["distance_finalized"]:
        distance_scores(r, r["stopped_at"])
        r["distance_finalized"] = True
    if (
        timed
        and r["mode"] == "tag"
        and any(
            r["scoring"][k]
            for k in ("catch_enabled", "time_enabled", "distance_enabled")
        )
    ):
        points = [
            score(r, t, current)["total"] if t["role"] != "eliminated" else -1
            for t in r["teams"]
        ]
        winners = [i for i, value in enumerate(points) if value == max(points)]
        text = "Time is up. Highest score wins (ties share victory)."
    r["phase"] = "finished"
    r["expires_at"] = now() + 12 * 60 * 60 * 1000
    r["winning_teams"] = sorted(set(winners))
    clear_game(r)
    for t in r["teams"]:
        t["active_ms"] = active_ms(r, t, current)
        t["active_since"] = None
        t["position"] = t["last_position"] = None
    event(r, text)


def start_game(r, current):
    r["phase"] = "playing"
    r["round"] = 1
    r["started_at"] = current
    for t in r["teams"]:
        for m in t["members"]:
            m["last"] = current
    r["head_start_until"] = current + r["head_start_seconds"] * 1000
    actives = set(
        r["initial_active"]
        if r["initial_active"] is not None
        else secrets.SystemRandom().sample(range(len(r["teams"])), r["active_count"])
    )
    for i in range(len(r["teams"])):
        set_role(
            r,
            i,
            active_role(r) if i in actives else "seeker",
            current,
            r["head_start_until"] if i in actives else 0,
        )
    event(
        r,
        f"Game started: {len(actives)} {active_role(r)}(s). Initial grace period begun.",
    )


def zone_view(r, current):
    z = r["zone"]
    if not z:
        return None
    if r["phase"] == "lobby":
        current = 0
    elif r["stopped_at"]:
        current = min(current, r["stopped_at"])
    radius = z["start_radius_m"]
    until = r["head_start_until"] if current < r["head_start_until"] else 0
    stage_index = -1
    next_stage = None
    target_radius = radius
    for i, stage in enumerate(z["stages"]):
        at = stage["at"]
        if current < at:
            next_stage = stage
            break
        stage_index = i
        target_radius = stage["radius_m"]
        end = at + stage["grace_seconds"] * 1000
        if at <= current < end:
            radius = radius + (target_radius - radius) * (current - at) / (end - at)
            until = end
        else:
            radius = target_radius
    return dict(
        z,
        radius_m=round(radius, 2),
        target_radius_m=target_radius,
        grace_until=until,
        stage_index=stage_index,
        next_stage=next_stage,
        ends_at=r["ends_at"],
        remaining_seconds=max(
            0,
            math.ceil(
                (
                    r["ends_at"]
                    - max(current, now() if r["phase"] == "lobby" else current)
                )
                / 1000
            ),
        ),
    )


def global_grace(r, current):
    if current < r["head_start_until"]:
        return r["head_start_until"]
    z = zone_view(r, current)
    return z["grace_until"] if z else 0


def resolve_hider(r, index, reason, current, convert=True):
    new = "seeker" if convert and r["hide_action"] == "convert" else "eliminated"
    set_role(r, index, new, current)
    r["round"] += 1
    event(
        r,
        f"{r['teams'][index]['name']} {reason}; {'now a seeker' if new=='seeker' else 'eliminated'}.",
    )


def finish_hide_if_done(r, current):
    if indices(r, "hider"):
        return
    survivors = indices(r, "survived")
    if survivors:
        finish(r, survivors, "Time is up. The surviving hiders win!", current)
    else:
        finish(
            r,
            indices(r, "seeker"),
            "All hiders are found or out. The seekers win!",
            current,
        )


def accept_claim(r, claim, current, automatic=False):
    r["pending"].pop(claim["id"], None)
    a, b = claim["submitted_by"], claim["target"]
    seeker, target = r["teams"][a], r["teams"][b]
    # Roles may have changed due to a forced removal or game cancellation.
    if (
        seeker["role"] != "seeker"
        or target["role"] != active_role(r)
        or seeker["epoch"] != claim["seeker_epoch"]
        or target["epoch"] != claim["target_epoch"]
    ):
        resolve(claim["record"], "void")
        return
    resolve(claim["record"], "auto-approved" if automatic else "approved")
    config = r["scoring"]
    seeker["catches"] += 1
    if config["catch_enabled"]:
        seeker["catch_points"] += config["catch_points"]
    prefix = "Automatically accepted" if automatic else "Approved"
    if r["mode"] == "tag":
        set_role(r, b, "seeker", current)
        set_role(
            r,
            a,
            "runner",
            current,
            min(r["ends_at"], current + r["head_start_seconds"] * 1000),
        )
        r["round"] += 1
        event(
            r,
            f"{prefix}: {seeker['name']} tagged {target['name']} and is now a runner!",
        )
    else:
        resolve_hider(
            r, b, f'was found by {seeker["name"]} ({prefix.lower()})', current
        )
        if r["phase"] == "playing":
            finish_hide_if_done(r, current)


def finalize_deadline(r, current):
    if r["pending"]:
        return
    if r["mode"] == "tag":
        if r["finish_winner"] is not None:
            finish(r, [r["finish_winner"]], r["finish_message"], current)
        else:
            finish(
                r,
                [],
                "Time is up. No runner reached their destination.",
                current,
                timed=True,
            )
        return
    # Positions used for the deadline were frozen before any reviews resolved.
    for index in indices(r, "hider"):
        if r["deadline_survivors"].get(index, False):
            set_role(r, index, "survived", r["ends_at"])
        else:
            resolve_hider(
                r, index, "did not have a fresh fix inside the final zone", r["ends_at"]
            )
    finish_hide_if_done(r, current)


def advance(r, current):
    if r["phase"] == "playing":
        cards.expire(r, current)
        for i in indices(r, "hider"):
            team = r["teams"][i]
            if not fresh(team, current):
                continue
            for c in list(team["curses"]):
                if c["name"] != "Tick Tock":
                    continue
                pos, zone = team["position"], r["zone"]
                ns = "North" if pos["lat"] >= zone["lat"] else "South"
                ew = "east" if (pos["lon"] - zone["lon"]) % 360 < 180 else "west"
                for seeker in indices(r, "seeker"):
                    cards.record(r, i, seeker, dict(cards.DECK["Tick Tock"],
                                 description=f"{team['name']} was in the {ns}-{ew} quarter."),
                                 current, "Zone quarter")
                team["curses"].remove(c)
    if r["phase"] == "lobby" and current >= r["ends_at"]:
        r["phase"] = "cancelled"
        clear_game(r)
        r["stopped_at"] = r["ends_at"]
        for t in r["teams"]:
            t["position"] = t["last_position"] = None
        event(r, "Game end reached before the lobby started.")
    if r["phase"] not in ("playing", "ending"):
        return
    if r["phase"] == "playing":
        monitor(r, min(current, r["ends_at"]))
        if r["phase"] == "finished":
            return
    # Freeze game at the configured end. Outstanding catches keep their full review window.
    if r["phase"] == "playing" and current >= r["ends_at"]:
        r["phase"] = "ending"
        r["stopped_at"] = r["ends_at"]
        if r["mode"] == "tag":
            distance_scores(r, r["ends_at"])
            r["distance_finalized"] = True
        else:
            z = zone_view(r, r["ends_at"])
            for i in indices(r, "hider"):
                t = r["teams"][i]
                p = t["position"]
                r["deadline_survivors"][i] = fresh(t, r["ends_at"]) and distance(
                    p["lat"], p["lon"], z["lat"], z["lon"]
                ) <= z["radius_m"] + min(50, p["accuracy"])
        event(r, "Time is up. Waiting for outstanding photo reviews.")
    for id, p in list(r["pending"].items()):
        if r["phase"] == "finished":
            return
        if id in r["pending"] and current >= p["expires_at"]:
            accept_claim(r, p, p["expires_at"], automatic=True)
    if r["phase"] == "ending":
        finalize_deadline(r, current)
        return
    if r["mode"] != "hide" or r["phase"] != "playing":
        return
    z = zone_view(r, current)
    if r["zone_stage_index"] != z["stage_index"]:
        r["zone_stage_index"] = z["stage_index"]
        for index in indices(r, "hider"):
            r["teams"][index]["outside_since"] = None
    if z["grace_until"] > current:
        for index in indices(r, "hider"):
            r["teams"][index]["outside_since"] = None
        return
    for idx in indices(r, "hider"):
        t = r["teams"][idx]
        p = t["position"]
        if not fresh(t, current):
            t["outside_since"] = None
            continue
        outside = distance(p["lat"], p["lon"], z["lat"], z["lon"]) > z[
            "radius_m"
        ] + min(50, p["accuracy"])
        if not outside:
            t["outside_since"] = None
            continue
        if t["outside_since"] is None:
            t["outside_since"] = current
            t["extra_seconds"] = 0
        if current - t["outside_since"] >= (z["remove_seconds"] + t["extra_seconds"]) * 1000 and not pending_for(r, idx):
            resolve_hider(r, idx, "remained outside the zone", current)
    finish_hide_if_done(r, current)


TICKET_MS = 30 * 60_000
# Review thresholds in km/h, not vehicle classifications.
SPEED_LIMITS = {"golden ticket": 400, "walk": 25, "tram": 95, "bus": 125, "metro": 150, "train": 400, "car": 160, "ferry": 100}


def transport(t, current):
    if cards.on_task(t):
        return "walk"
    if current < t["timers"].get("Golden Ticket", 0):
        return "golden ticket"
    mode = t["transport"]
    if current < t["tickets"].get(mode, {}).get("until", 0):
        return mode
    return "walk"


def travel_status(t, current):
    mode = transport(t, current)
    p = t["position"]
    sample = t["motion"]
    if not fresh(t, current):
        state = "offline" if all(m["offline"] for m in live(t)) else "signal_lost"
        return dict(state=state, mode=mode, last_at=p["captured_at"] if p else None)
    if not sample or sample["key"][1] != mode or current - sample["fix"]["captured_at"] > 35000:
        return dict(state="checking", mode=mode)
    return dict(state=sample["state"], mode=mode)


def check_motion(r, me, member, current):
    t = r["teams"][me]
    fix = member["fix"]
    if r["phase"] != "playing" or fix["accuracy"] > 30:
        t["motion"] = None
        return
    mode = transport(t, current)
    key = (member["id"], mode, fix["role_epoch"])
    sample = t["motion"]
    if not sample or sample["key"] != key:
        t["motion"] = dict(key=key, fix=fix, speeds=[], state="checking")
        return
    old = sample["fix"]
    elapsed = (fix["captured_at"] - old["captured_at"]) / 1000
    if elapsed > 35 or current - old["updated_at"] > 35000:
        t["motion"] = dict(key=key, fix=fix, speeds=[], state="checking")
        return
    if elapsed < 15:
        return
    sample["fix"] = fix
    speeds = sample["speeds"]
    metres = distance(old["lat"], old["lon"], fix["lat"], fix["lon"])
    speed = (metres - old["accuracy"] - fix["accuracy"]) * 3.6 / elapsed
    # Motion and ticket validity are independent: a bus can be stopped.
    uncertainty = max(old["accuracy"], fix["accuracy"])
    if speed > 550:
        sample["state"] = "checking"
    elif metres >= max(12, uncertainty * 1.5):
        sample["state"] = "moving"
    elif uncertainty <= 15 and metres <= max(6, uncertainty):
        sample["state"] = "stationary"
    else:
        sample["state"] = "checking"
    if sample["state"] == "moving" and metres > old["accuracy"] + fix["accuracy"]:
        for frozen in t["curses"]:
            started = frozen.get("started")
            if (frozen["name"] not in cards.FROZEN or not started
                    or not started <= old["captured_at"] < current < frozen["until"]
                    or current - frozen.get("warned", -60000) < 60000):
                continue
            frozen["warned"] = current
            text = f"{t['name']}: movement detected during {frozen['name']}. Stay in one safe place."
            r["movement_flags"].append(dict(team=me, time=current, text=text, mode=mode, frozen=True))
            r["movement_flags"] = r["movement_flags"][-100:]
            break
    if speed <= SPEED_LIMITS[mode] or speed > 550:
        speeds.clear()
        return
    speeds.append(speed)
    if len(speeds) < 3:
        return
    minimum = int(min(speeds))
    speeds.clear()
    if current - t["flag_times"].get(mode, -300000) < 300000:
        return
    t["flag_times"][mode] = current
    label = "walking / no ticket selected" if mode == "walk" else ("Golden Ticket" if mode == "golden ticket" else mode + " ticket")
    text = (f"{t['name']} ({label}): sustained movement of at least "
            f"{minimum} km/h over 45+ seconds. Check transport selection.")
    r["movement_flags"].append(dict(team=me, time=current, text=text,
                                    mode=mode, minimum_kmh=minimum))
    r["movement_flags"] = r["movement_flags"][-100:]


def economy_view(r, me, current, host):
    own = r["teams"][me]
    claims = [
        {key: attempt[key] for key in ("team", "challenge", "status", "id", "image")}
        for attempt in own["challenge_claims"].values()
    ]
    return {
        "tokens": own["tokens"],
        "ticket_prices": cards.prices(r, own),
        "ticket_rates": ({mode: cents / 100 for mode, cents in r["rate_hundredths"].items()}
                         if r["rate_hundredths"] is not None else None),
        "ticket_percent": cards.ticket_percent(own),
        "bus_options": [dict(minutes=m, discount=d, price=cards.prices(r, own, m)["bus"])
                        for m, d in cards.BUS_DISCOUNTS.items()
                        if r["rate_hundredths"] is None or "bus" in r["rate_hundredths"]],
        "ticket_minutes": TICKET_MS // 60000,
        "tickets": own["tickets"],
        "transport": transport(own, current),
        "movement_flags": r["movement_flags"] if host else [],
        **cards.summary(r, me, current),
        "challenges": r["challenges"],
        "challenge_claims": claims,
    }


def card_sight(r, me, result, current):
    own = r["teams"][me]
    timers = own["timers"]
    radar = timers.get("Radar Pulse", 0) > current
    sense = timers.get("Sixth Sense", 0) > current
    watch = timers.get("Inside Information", 0) > current
    if not (radar or sense or watch):
        return
    for i, t in enumerate(r["teams"]):
        if i == me or t["role"] not in cards.ACTIVE or not fresh(t, current):
            continue
        p = t["position"]
        if own["role"] == "seeker" and (
            t["timers"].get("Ghost Mode", 0) > current
            or current < t["protected_until"] or p["updated_at"] < t["protected_until"]
        ):
            continue
        d = math.inf
        if fresh(own, current):
            a = own["position"]
            d = distance(a["lat"], a["lon"], p["lat"], p["lon"])
        if sense and d <= 200 and t["role"] == "seeker":
            result["seeker_nearby"] = True
        tracked = watch and t["role"] == "seeker" and own["watch"] == (i, t["epoch"])
        if tracked or (radar and d <= 300):
            result["card_positions"].append(dict(
                public_position(p), index=i, name=t["name"],
                same_role=own["role"] == t["role"], radar=radar and d <= 300,
            ))


def view(r, me, member):
    current = now()
    advance(r, current)
    phase = r["phase"]
    own = r["teams"][me]
    grace = global_grace(r, current) if phase == "playing" else 0
    if phase == "playing" and grace > current:
        phase = "head_start"
    team_data = []
    for i, t in enumerate(r["teams"]):
        sc = score(r, t, current)
        members = live(t)
        leader = members[0] if members else None
        team_data.append(
            dict(
                index=i,
                name=t["name"],
                joined=bool(t["members"]),
                colour=t["colour"],
                members=[
                    dict(
                        name=m["name"],
                        leader=m is leader,
                        out=m["out"],
                        offline=m["offline"],
                        ready=fresh_position(m["fix"], current),
                    )
                    for m in t["members"]
                ],
                gps_ready=fresh(t, current)
                and (
                    phase != "lobby"
                    or all(fresh_position(m["fix"], current) for m in t["members"])
                ),
                role=t["role"],
                role_epoch=t["epoch"],
                protected_until=t["protected_until"],
                points=sc["total"],
                score=sc,
                catches=t["catches"],
                distance_remaining_m=t["distance_remaining_m"],
                pending=pending_for(r, i) is not None,
            )
        )
    visible = [
        e
        for parties, e in r["logs"]
        if not parties or me in parties or r["public_logs"]
    ]
    result = dict(
        player=member["name"],
        away_since=member["away"],
        separation_warning=(member["separation"] if member["away"] is not None
                            and r["phase"] == "playing" and own["role"] in cards.ACTIVE else None),
        last_gps=member["last"],
        alerts=r["alerts"],
        notice_order=r.get("notice_order", 0),
        logs=visible,
        public_logs=r["public_logs"],
        latest_update=r["updates"][-1] if r["updates"] else None,
        update_count=len(r["updates"]),
        revision=sum(1 for u in r["updates"] if u["status"] != "pending"),
        code=r["code"],
        team=me,
        host=me == 0 and not member["out"],
        mode=r["mode"],
        phase=phase,
        round=r["round"],
        role=own["role"],
        role_epoch=own["epoch"],
        own_protected_until=own["protected_until"],
        winning_teams=r["winning_teams"],
        teams=team_data,
        active_count=r["active_count"],
        seeker_count=r["seeker_count"],
        hide_action=r["hide_action"],
        head_start_seconds=r["head_start_seconds"],
        head_start_until=grace or r["head_start_until"],
        grace_until=grace,
        ends_at=r["ends_at"],
        server_time=current,
        scoring=r["scoring"],
        seekers_visible=r["seekers_visible"],
        share_destinations=r["share_destinations"],
        other_destinations=[
            dict(index=i, name=t["name"], colour=t["colour"],
                 destination=t["destination"], lat=t["lat"], lon=t["lon"])
            for i, t in enumerate(r["teams"]) if i != me
        ] if r["share_destinations"] else [],
        destination=(
            {k: own[k] for k in ("destination", "lat", "lon", "colour")}
            if r["mode"] == "tag"
            else None
        ),
        zone=zone_view(r, current),
        outside_seconds_remaining=None,
        reveal_seconds_remaining=None,
        own_revealed=False,
        own_position=public_position(own["position"]) if own["position"] else None,
        card_positions=[],
        seeker_nearby=False,
        runner_positions=[],
        metro_positions=[],
        transit_positions=[],
        seeker_positions=[],
        revealed_positions=[],
        pending_catch=None,
        pending_count=len(r["pending"]),
        review_claims=[],
        event=visible[-1] if visible else None,
        economy=economy_view(r, me, current, me == 0 and not member["out"]),
    )
    if member["out"]:
        result["role"] = "eliminated"
        result["economy"]["photos"] = []
    if result["own_position"]:
        result["own_position"]["colour"] = own["colour"]
    if r["phase"] == "playing" and not member["out"]:
        if r["mode"] == "tag" and own["role"] == "seeker":
            for i in indices(r, "runner"):
                t = r["teams"][i]
                p = t["position"]
                if t["timers"].get("Ghost Mode", 0) > current:
                    continue
                if (
                    current >= t["protected_until"]
                    and fresh(t, current)
                    and p["updated_at"] >= t["protected_until"]
                ):
                    result["runner_positions"].append(
                        dict(
                            public_position(p),
                            index=i,
                            colour=t["colour"],
                            name=t["name"],
                        )
                    )
                elif (
                    p and p["role_epoch"] == t["epoch"]
                    and p["updated_at"] >= t["protected_until"]
                    and current >= t["protected_until"]
                    and p["updated_at"] >= t["timers"].get("Ghost Mode", 0)
                    and transport(t, current) != "walk"
                ):
                    mode = transport(t, current)
                    field = "metro_positions" if mode == "metro" else "transit_positions"
                    result[field].append(dict(
                        public_position(p), index=i, colour=t["colour"], name=t["name"],
                        transport=mode + " (last known)",
                    ))
            if r["seekers_visible"]:
                for i in indices(r, "seeker"):
                    t = r["teams"][i]
                    if i != me and fresh(t, current):
                        result["seeker_positions"].append(
                            dict(
                                public_position(t["position"]),
                                index=i,
                                colour=t["colour"],
                                name=t["name"],
                            )
                        )
        elif r["mode"] == "hide" and not grace:
            z = r["zone"]
            for i in indices(r, "hider"):
                t = r["teams"][i]
                if t["outside_since"] is None or not fresh(t, current):
                    continue
                elapsed = (current - t["outside_since"]) / 1000
                revealed = elapsed >= z["reveal_seconds"]
                if i == me:
                    result["outside_seconds_remaining"] = max(
                        0, math.ceil(z["remove_seconds"] + own["extra_seconds"] - elapsed)
                    )
                    result["reveal_seconds_remaining"] = max(
                        0, math.ceil(z["reveal_seconds"] - elapsed)
                    )
                    result["own_revealed"] = revealed
                elif revealed:
                    result["revealed_positions"].append(
                        dict(
                            public_position(t["position"]),
                            index=i,
                            colour=t["colour"],
                            name=t["name"],
                        )
                    )
    for p in r["pending"].values():
        summary = {k: p[k] for k in ("id", "submitted_by", "target", "expires_at")}
        summary.update(
            can_vote=not member["out"] and me != p["submitted_by"],
            order=p["order"], votes=0, total_votes=1,
        )
        result["review_claims"].append(summary)
        if me in (p["submitted_by"], p["target"]):
            result["pending_catch"] = summary
    if r["phase"] == "playing" and not member["out"] and own["role"] in cards.ACTIVE:
        card_sight(r, me, result, current)
        if cards.effect(own, "Signal Lost"):
            result["runner_positions"] = []
            result["metro_positions"] = []
            result["transit_positions"] = []
            result["card_positions"] = [p for p in result["card_positions"] if p["same_role"]]
        if own["role"] == "seeker" and r["mode"] == "hide":
            visible_hiders = {p["index"] for p in result["revealed_positions"]}
            for i in indices(r, "hider"):
                t = r["teams"][i]
                if i not in visible_hiders and cards.effect(t, "Wanted") and fresh(t, current):
                    result["revealed_positions"].append(dict(
                        public_position(t["position"]), index=i, colour=t["colour"], name=t["name"]
                    ))
    # Never use the scoreboard to disclose movement hidden by map rules.
    if r["phase"] == "playing" and not member["out"] and own["role"] in cards.ACTIVE:
        team_data[me]["travel"] = travel_status(own, current)
        if result["own_position"]:
            result["own_position"]["travel"] = team_data[me]["travel"]
        for field in ("runner_positions", "revealed_positions", "seeker_positions",
                      "metro_positions", "transit_positions", "card_positions"):
            for point in result[field]:
                i = point["index"]
                status = travel_status(r["teams"][i], current)
                team_data[i]["travel"] = point["travel"] = status
                point.setdefault("transport", status["mode"])
    return result


def validate_photo(encoded):
    try:
        raw = base64.b64decode(encoded, validate=True)
        if len(raw) > PHOTO_MAX_BYTES:
            raise ValueError("Photo too large")
        with Image.open(io.BytesIO(raw)) as im:
            if im.format != "JPEG" or not (
                32 <= im.width <= 1600 and 32 <= im.height <= 1600
            ):
                raise ValueError("Invalid photo size or type")
            im.load()
            im.thumbnail((1000, 1000))
            out = io.BytesIO()
            im.convert("RGB").save(out, "JPEG", quality=78, optimize=True)
        content = out.getvalue()
        if len(content) > PHOTO_MAX_BYTES:
            raise ValueError("Compressed photo too large")
        return base64.b64encode(content).decode("ascii")
    except (
        ValueError,
        OSError,
        binascii.Error,
        UnidentifiedImageError,
        Image.DecompressionBombError,
    ):
        fail(400, "Invalid JPEG catch photo. Take a new photo and retry.")


@app.get("/health")
def health(catalog: bool = False):
    result = {"ok": True, "game": "Pixelbound", "version": 5, "release": "0.1.0"}
    if catalog:
        result["cards"] = list(cards.DECK.values())
    return result


@app.get("/")
def root():
    return {"name": "Pixelbound", "health": "/health"}


@app.post("/rooms")
def create(data: CreateRoom):
    with LOCK:
        current = now()
        prune_expired(current)
        if len(ROOMS) >= 200:
            fail(503, "Server full; try again later.")
        if data.disabled_cards.difference(cards.DECK):
            fail(400, "Unknown name in disabled_cards. Check the card catalogue.")
        if data.ticket_rates is not None and "ticket_prices" in data.model_fields_set:
            fail(400, "Choose either per-minute rates or legacy flat prices.")
        rates = None if data.ticket_rates is None else {
            mode: int(rate * 100) for mode, rate in data.ticket_rates.items()
        }
        n = len(data.teams)
        if data.active_count + data.seeker_count != n:
            fail(400, "Runner/hider and seeker counts must match the team slots.")
        if data.initial_active is not None and (
            len(data.initial_active) != data.active_count
            or len(set(data.initial_active)) != data.active_count
            or any(i < 0 or i >= n for i in data.initial_active)
        ):
            fail(400, "Select exactly the configured number of initial runners/hiders.")
        if len({t.name.strip().casefold() for t in data.teams}) != n or any(
            not t.name.strip() for t in data.teams
        ):
            fail(400, "Use distinct non-empty team names.")
        if (
            not current + data.head_start_seconds * 1000
            < data.ends_at
            <= current + 7 * DAY
        ):
            fail(
                400,
                "Choose an end time after the initial grace period, within the next seven days.",
            )
        if data.mode == "tag":
            if any(
                not t.destination
                or not t.destination.strip()
                or t.lat is None
                or t.lon is None
                for t in data.teams
            ):
                fail(400, "Choose a finish name and map location for each team.")
        else:
            if data.scoring.distance_enabled:
                fail(400, "Distance scoring is only available in Tag.")
            z = data.zone
            if not z or z.reveal_seconds >= z.remove_seconds:
                fail(
                    400, "Choose a zone and a removal time longer than the reveal time."
                )
            prev_radius, prev_end = (
                z.start_radius_m,
                current + data.head_start_seconds * 1000,
            )
            for stage in z.stages:
                if (
                    stage.at < prev_end
                    or stage.radius_m >= prev_radius
                    or stage.at + stage.grace_seconds * 1000 >= data.ends_at
                ):
                    fail(
                        400,
                        "Stages must shrink in chronological order, without overlapping grace periods, and finish before the game ends.",
                    )
                prev_radius, prev_end = (
                    stage.radius_m,
                    stage.at + stage.grace_seconds * 1000,
                )
        code = random_code()
        while code in ROOMS:
            code = random_code()
        teams = [
            dict(
                t.model_dump(),
                members=[],
                position=None,
                last_position=None,
                role="waiting",
                epoch=0,
                protected_until=0,
                outside_since=None,
                catches=0,
                catch_points=0,
                distance_points=0,
                distance_remaining_m=None,
                active_ms=0,
                active_since=None,
                tokens=data.starting_tokens,
                tickets={mode: dict(quantity=0, until=0, durations={})
                         for mode in data.ticket_prices.model_dump()},
                transport="walk",
                motion=None,
                flag_times={},
                curses=[],
                inventory={},
                timers={},
                watch=None,
                extra_seconds=0,
                offer=None,
                challenge_claims={},
            )
            for t in data.teams
        ]
        used = {t["colour"] for t in teams if t["colour"] is not None}
        if len(used) != sum(t["colour"] is not None for t in teams):
            fail(400, "Each team needs a different colour.")
        available = iter(sorted(set(range(32)) - used))
        for t in teams:
            if t["colour"] is None:
                t["colour"] = next(available)
        member = add_member(teams[0], data.player)
        r = dict(
            ticket_prices=data.ticket_prices.model_dump(),
            rate_hundredths=rates,
            disabled_cards=data.disabled_cards,
            movement_flags=[],
            public_logs=data.public_logs,
            logs=[],
            alerts=[],
            updates=[],
            images={},
            bytes=0,
            code=code,
            mode=data.mode,
            teams=teams,
            active_count=data.active_count,
            seeker_count=data.seeker_count,
            initial_active=data.initial_active,
            hide_action=data.hide_action,
            zone=data.zone.model_dump() if data.mode == "hide" else None,
            created_at=current,
            expires_at=data.ends_at + 12 * 60 * 60 * 1000,
            phase="lobby",
            round=0,
            winning_teams=[],
            head_start_seconds=data.head_start_seconds,
            head_start_until=0,
            ends_at=data.ends_at,
            started_at=0,
            stopped_at=0,
            scoring=data.scoring.model_dump(),
            seekers_visible=data.seekers_visible and data.mode == "tag",
            share_destinations=data.share_destinations and data.mode == "tag",
            distance_finalized=False,
            deadline_survivors={},
            zone_stage_index=-1,
            finish_winner=None,
            finish_message="",
            pending={},
            event=None,
            prices=dict(spin=data.spin_price, draw=data.draw_price),
            challenges=[x.model_dump() for x in data.challenges],
            card_photos={},
            effects=[],
        )
        ROOMS[code] = r
        event(r, "Lobby created.")
        return {"token": member["token"], "state": view(r, 0, member)}


@app.get("/rooms/{code}/slots")
def slots(code: str):
    with LOCK:
        r = room_for(code)
        if r["phase"] != "lobby" or now() >= r["ends_at"]:
            fail(409, "This game has already started or ended.")
        return {
            "mode": r["mode"],
            "active_count": r["active_count"],
            "seeker_count": r["seeker_count"],
            "teams": [
                dict(
                    index=i,
                    name=t["name"],
                    joined=bool(t["members"]),
                    colour=t["colour"],
                    count=len(t["members"]),
                    initial_role=(
                        (active_role(r) if i in r["initial_active"] else "seeker")
                        if r["initial_active"] is not None
                        else None
                    ),
                )
                for i, t in enumerate(r["teams"])
            ],
        }


@app.post("/rooms/{code}/join")
def join(code: str, data: JoinRoom):
    with LOCK:
        r = room_for(code)
        if r["phase"] != "lobby" or now() >= r["ends_at"]:
            fail(409, "This game has already started or ended.")
        if data.team >= len(r["teams"]):
            fail(404, "Team slot does not exist.")
        t = r["teams"][data.team]
        if sum(len(x["members"]) for x in r["teams"]) >= 256:
            fail(409, "Lobby full.")
        member = add_member(
            t,
            data.player if data.player is not None else f"Player {len(t['members'])+1}",
        )
        event(r, f"{member['name']} joined {t['name']}.")
        return {"token": member["token"], "state": view(r, data.team, member)}


@app.get("/rooms/{code}/state")
def state(code: str, authorization: AUTH = None):
    """Return the signed-in player's game state.

    separation_warning is null or a private warning with order, final and deadline
    (Unix milliseconds). The final warning replaces the first after four minutes
    beyond 20 m. Clear both when the field is null. Use order to queue notices.
    """
    with LOCK:
        r = room_for(code)
        return view(r, *authenticate(r, authorization))


@app.post("/rooms/{code}/start")
def start(code: str, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        current = now()
        if me != 0:
            fail(403, "Only the host can start.")
        if r["phase"] != "lobby":
            fail(409, "Game already started.")
        if not all(
            t["members"]
            and fresh(t, current)
            and all(fresh_position(m["fix"], current) for m in t["members"])
            for t in r["teams"]
        ):
            fail(
                409, "All configured teams must join and have a fresh accurate GPS fix."
            )
        grace_end = current + r["head_start_seconds"] * 1000
        if grace_end >= r["ends_at"] or (
            r["zone"]
            and r["zone"]["stages"]
            and grace_end > r["zone"]["stages"][0]["at"]
        ):
            fail(
                409,
                "Too late to start: initial grace would overlap the first stage or game end. Create a new lobby with later times.",
            )
        start_game(r, current)
        return view(r, me, member)


@app.post("/rooms/{code}/location")
def location(code: str, data: Position, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        current = now()
        advance(r, current)
        t = r["teams"][me]
        if (
            r["phase"] not in ("lobby", "playing")
            or t["role"] in ("eliminated", "survived")
            or data.role_epoch != t["epoch"]
        ):
            return view(r, me, member)
        if not current - 60000 <= data.captured_at <= current + 15000:
            fail(400, "GPS fix is stale or the phone clock is incorrect.")
        if member["out"]:
            return view(r, me, member)
        old = member["fix"]
        if (
            old
            and data.captured_at <= old["captured_at"]
            and old["role_epoch"] == data.role_epoch
        ):
            return view(r, me, member)
        if data.accuracy > MAX_ACCURACY or data.captured_at < current - FRESH_MS:
            return view(r, me, member)
        if member["offline"]:
            member["offline"] = False
            event(r, f"{member['name']} ({t['name']}) reconnected.")
            if member is live(t)[0]:
                for teammate in live(t):
                    teammate["away"] = None
                t["outside_since"] = None
        member.update(last=current, fix=dict(data.model_dump(), updated_at=current))
        if member is not live(t)[0]:
            return view(r, me, member)
        old = t["position"]
        if old and data.captured_at <= old["captured_at"]:
            return view(r, me, member)
        if old and current - old["updated_at"] > FRESH_MS:
            t["outside_since"] = None
        check_motion(r, me, member, current)
        t["position"] = dict(data.model_dump(), updated_at=current)
        if data.accuracy <= MAX_ACCURACY:
            t["last_position"] = t["position"].copy()
        advance(r, current)
        if (
            r["mode"] == "tag"
            and r["phase"] == "playing"
            and t["role"] == "runner"
            and not pending_for(r, me)
            and data.accuracy <= MAX_ACCURACY
            and distance(data.lat, data.lon, t["lat"], t["lon"]) <= WIN_RADIUS
        ):
            # A finish locks in victory and scoring time, but existing photo votes keep their full window.
            r["stopped_at"] = current
            r["phase"] = "ending"
            r["finish_winner"] = me
            r["finish_message"] = f"{t['name']} reached its destination and won!"
            distance_scores(r, current)
            r["distance_finalized"] = True
            event(r, r["finish_message"] + " Finalising photo reviews.")
            finalize_deadline(r, current)
        return view(r, me, member)


@app.post("/rooms/{code}/catch")
def catch(code: str, data: PhotoCatch, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        current = now()
        advance(r, current)
        check_member(member)
        if r["phase"] != "playing" or global_grace(r, current) > current:
            fail(
                409, "Catches are disabled during grace periods and after the game end."
            )
        if me == data.target or data.target >= len(r["teams"]):
            fail(400, "Choose a valid target team.")
        seeker, target = r["teams"][me], r["teams"][data.target]
        if seeker["role"] != "seeker" or target["role"] != active_role(r):
            fail(409, "The selected teams are not an active seeker and target.")
        if seeker["epoch"] != data.seeker_epoch or target["epoch"] != data.target_epoch:
            fail(409, "One of the selected teams changed roles; try again.")
        if current < target["protected_until"]:
            fail(409, "This runner is still in their grace period.")
        if pending_for(r, me) or pending_for(r, data.target):
            fail(409, "One of the selected teams already has a pending catch.")
        if (
            not current - 120000 <= data.captured_at <= current + 15000
            or data.captured_at < r["started_at"]
        ):
            fail(400, "Take a new photo at the catch.")
        if (
            data.captured_at < target["protected_until"]
            or global_grace(r, data.captured_at) > data.captured_at
        ):
            fail(409, "This photo was captured during a grace period.")
        if not fresh(target, current) or not fresh(seeker, current):
            fail(409, "Both selected teams need a fresh GPS fix to submit a catch.")
        a, b = target["position"], seeker["position"]
        if (
            a["updated_at"] < max(target["protected_until"], r["head_start_until"])
            or distance(a["lat"], a["lon"], b["lat"], b["lon"]) > CATCH_RADIUS
        ):
            fail(409, "Teams are too far apart or GPS has not updated since grace.")
        if (
            sum(
                len(p["photo"])
                for room in ROOMS.values()
                for p in room["pending"].values()
            )
            + len(data.photo)
            > PHOTO_BUDGET
        ):
            fail(503, "Photo review capacity is busy. Try again shortly.")
        image = validate_photo(data.photo)
        entry = record(
            r,
            "catch",
            me,
            member,
            image,
            target=data.target,
            captured_at=data.captured_at,
        )
        id = entry["id"]
        r["pending"][id] = dict(
            id=id,
            submitted_by=me,
            target=data.target,
            seeker_epoch=seeker["epoch"],
            target_epoch=target["epoch"],
            expires_at=current + PHOTO_TIMEOUT_MS,
            photo=image,
            record=entry,
            order=cards.notice_order(r),
        )
        event(
            r,
            f"{seeker['name']} submitted a catch for {target['name']}. First review decides the catch.",
        )
        return view(r, me, member)


@app.get("/rooms/{code}/catch/{id}/photo")
def catch_photo(code: str, id: str, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        authenticate(r, authorization)
        advance(r, now())
        p = r["pending"].get(id)
        if not p:
            fail(404, "This catch is no longer pending.")
        return {"id": id, "photo": p["photo"]}


@app.post("/rooms/{code}/catch/decision")
def decision(code: str, data: CatchDecision, authorization: AUTH = None):
    """Apply the first decision from another team. A closed or own-team catch returns HTTP 409."""
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        current = now()
        advance(r, current)
        p = r["pending"].get(data.id)
        if r["phase"] not in ("playing", "ending") or not p:
            fail(409, "This catch is no longer pending.")
        check_member(member)
        if me == p["submitted_by"]:
            fail(409, "Your team cannot approve or reject its own catch.")
        if not data.accept:
            resolve(
                p["record"], "rejected", member["name"] + " / " + r["teams"][me]["name"]
            )
            del r["pending"][data.id]
            event(r, f"{r['teams'][me]['name']} rejected the photo catch.")
        else:
            accept_claim(r, p, current)
        return view(r, me, member)


def economy_player(r, me):
    advance(r, now())
    t = r["teams"][me]
    if r["phase"] != "playing" or t["role"] not in ("runner", "hider", "seeker"):
        fail(409, "Only active teams can use the token economy before game end.")
    return t


@app.post("/rooms/{code}/shop/ticket")
def ticket(code: str, data: TicketAction, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        t = economy_player(r, me)
        check_member(member)
        current = now()
        mode = data.mode
        entry = t["tickets"].get(mode)
        if entry is None and data.action != "select":
            fail(400, "Only standard tickets can be purchased and activated.")
        locks = cards.restrictions(t)
        if mode != "walk" and locks["task"]:
            fail(409, "Complete your Herculean Task before using transport.")
        rates = r["rate_hundredths"]
        if data.action != "select" and rates is not None:
            if mode not in rates:
                fail(409, "This standard transport mode is disabled.")
            if data.minutes is None:
                fail(400, "Select a ticket duration in minutes.")
        elif data.minutes is not None and (mode != "bus" or data.action == "select"):
            fail(400, "Duration does not apply to this action.")
        minutes = data.minutes or TICKET_MS // 60000
        if mode == "bus" and minutes not in cards.BUS_DISCOUNTS:
            fail(400, "Bus tickets are available for 10, 20 or 30 minutes.")
        if data.action == "activate" and transport(t, current) == "golden ticket":
            fail(409, "Golden Ticket already covers this journey.")
        if data.action == "buy":
            price = cards.prices(r, t, minutes)[mode]
            if locks["tickets"] or (price and locks["wallet"]):
                fail(409, "An active curse blocks ticket purchases.")
            if data.quoted_price is not None and price != data.quoted_price:
                fail(409, "Ticket price changed. Review it and try again.")
            if t["tokens"] < price:
                fail(409, "Not enough tokens.")
            t["tokens"] -= price
            entry["quantity"] += 1
            entry["durations"][minutes] = entry["durations"].get(minutes, 0) + 1
            extra = cards.inflation(t)
            if extra:
                t["curses"].remove(extra)
        else:
            if data.action == "activate":
                if not entry["durations"].get(minutes) or entry["until"] > current:
                    fail(409, "An unused ticket and no running timer are required.")
                entry["quantity"] -= 1
                entry["durations"][minutes] -= 1
                if not entry["durations"][minutes]:
                    del entry["durations"][minutes]
                entry["until"] = current + minutes * 60000
            elif (mode != "walk" and t["timers"].get("Golden Ticket", 0) <= current
                  and (not entry or entry["until"] <= current)):
                fail(409, "Activate a valid ticket for this transport first.")
            if transport(t, current) != mode:
                t["motion"] = None
            t["transport"] = mode
        return view(r, me, member)


@app.post("/rooms/{code}/cards/draw")
def draw(code: str, data: Draw, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        economy_player(r, me)
        check_member(member)
        wheel = cards.offer(r, me, data.method, now())
        result = view(r, me, member)
        if wheel:
            result["wheel"] = wheel
        return result


@app.post("/rooms/{code}/cards/pick")
def pick(code: str, data: Pick, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        economy_player(r, me)
        check_member(member)
        cards.pick(r, me, data.offer, data.slot, now(), data.replace, data.decline)
        return view(r, me, member)


@app.post("/rooms/{code}/cards/discard")
def discard_card(code: str, data: Discard, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        economy_player(r, me)
        check_member(member)
        cards.discard(r["teams"][me], data.name)
        return view(r, me, member)


@app.post("/rooms/{code}/cards/use")
def use_card(code: str, data: UseCard, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        economy_player(r, me)
        check_member(member)
        cards.use(r, me, data.name, data.target, now(), data.curse_id)
        return view(r, me, member)


@app.post("/rooms/{code}/cards/curse")
def resolve_curse(code: str, data: CurseAction, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        t = economy_player(r, me)
        check_member(member)
        current = now()
        if data.action == "photo":
            c = next((c for c in t["curses"] if c["id"] == data.uid
                      and c["name"] == "Say Cheese" and c["until"] > current), None)
            if not c or not data.photo:
                fail(409, "An active Say Cheese request and photo are required.")
            image = validate_photo(data.photo)
            if sum(room["bytes"] for room in ROOMS.values()) + len(image) > 64000000:
                fail(503, "Evidence storage full.")
            seekers = indices(r, "seeker")
            r["card_photos"][data.uid] = dict(team=me, seekers=seekers, photo=image, at=current)
            r["bytes"] += len(image)
            t["curses"].remove(c)
            for i in seekers:
                cards.record(r, me, i, cards.DECK["Say Cheese"], current, "Photo shared in Inventory")
        else:
            cards.resolve_active(r, me, data.uid, data.action, current)
        return view(r, me, member)


@app.get("/rooms/{code}/cards/photos/{uid}")
def card_photo(code: str, uid: str, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        t = economy_player(r, me)
        check_member(member)
        photo = r["card_photos"].get(uid)
        if not photo or me not in photo["seekers"] or t["role"] != "seeker":
            fail(404, "Photo unavailable.")
        return {"photo": photo["photo"]}


@app.post("/rooms/{code}/challenges/submit")
def submit_challenge(code: str, data: ChallengeSubmit, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        t = economy_player(r, me)
        check_member(member)
        if data.challenge >= len(r["challenges"]):
            fail(404, "Challenge not found.")
        prior = t["challenge_claims"].get(data.challenge)
        if prior and prior["status"] in ("pending", "approved"):
            fail(409, "Challenge already submitted or completed.")
        task = r["challenges"][data.challenge]
        image = validate_photo(data.photo) if data.photo else None
        entry = record(
            r,
            "challenge",
            me,
            member,
            image,
            challenge=data.challenge,
            note=data.note.strip(),
            **task,
        )
        t["challenge_claims"][data.challenge] = entry
        resolve(entry, "approved", "Automatic")
        t["tokens"] += task["reward"]
        event(r, f"{t['name']} completed {task['name']} (+{task['reward']} tokens).", [me])
        return view(r, me, member)


@app.post("/rooms/{code}/leave")
def leave(code: str, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        me, member = authenticate(r, authorization)
        t = r["teams"][me]
        advance(r, now())
        if r["phase"] == "lobby" and (me != 0 or len(t["members"]) > 1):
            t["members"].remove(member)
            t["position"] = t["last_position"] = (
                t["members"][0]["fix"] if t["members"] else None
            )
            event(r, f"{member['name']} left {t['name']}.")
        elif r["phase"] == "playing" and not member["out"]:
            monitor(r, now(), leaving=member)
        elif r["phase"] == "lobby":
            r["phase"] = "cancelled"
            r["expires_at"] = now() + 12 * 60 * 60 * 1000
            r["stopped_at"] = min(now(), r["ends_at"])
            clear_game(r)
            for team in r["teams"]:
                team["active_ms"] = active_ms(r, team, now())
                team["active_since"] = None
                team["position"] = team["last_position"] = None
            event(r, f"{t['name']} left. Game cancelled.")
        return {"ok": True}


@app.get("/rooms/{code}/updates")
def updates(code: str, before: int = 2000, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        authenticate(r, authorization)
        advance(r, now())
        end = max(0, min(before, len(r["updates"])))
        return dict(
            entries=r["updates"][max(0, end - 25) : end][::-1], before=max(0, end - 25)
        )


@app.get("/rooms/{code}/updates/{id}/photo")
def evidence(code: str, id: str, authorization: AUTH = None):
    with LOCK:
        r = room_for(code)
        authenticate(r, authorization)
        if id not in r["images"]:
            fail(404, "No image attached.")
        return {"photo": r["images"][id]}


@app.get("/rooms/{code}/report.pdf")
def report(code: str, authorization: AUTH = None):
    from fastapi.responses import Response
    from report import render

    with LOCK:
        r = room_for(code)
        authenticate(r, authorization)
        advance(r, now())
        if r["phase"] not in ("finished", "cancelled"):
            fail(409, "Game is still open.")
        # Terminal records are immutable. Render outside the gameplay lock.
        teams = [
            dict(
                name=t["name"],
                players=", ".join(
                    m["name"] + (" (" + m["out"] + ")" if m["out"] else "")
                    for m in t["members"]
                ),
                points=score(r, t, now())["total"],
                catches=t["catches"],
                tokens=t["tokens"],
            )
            for t in r["teams"]
        ]
    return Response(
        render(r, teams),
        media_type="application/pdf",
        headers={
            "Content-Disposition": f'attachment; filename="Pixelbound-{r["code"]}.pdf"'
        },
    )
