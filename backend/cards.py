"""Server-owned card catalogue, offers and team inventory."""
import csv
import secrets
from pathlib import Path

from fastapi import HTTPException

HAND_LIMIT = 5
RARITY_WEIGHTS = {"common": 55, "uncommon": 35, "rare": 25, "epic": 15, "legendary": 5}
BUS_DISCOUNTS = {10: 0, 20: 10, 30: 15}
ACTIVE = {"runner", "hider", "seeker"}
TIMERS = {"Ghost Mode": 5, "Golden Ticket": 60, "Radar Pulse": 1,
          "Inside Information": 5, "Sixth Sense": 10}
BOOTS = "These Boots Were Made for Walking"
DURATIONS = {BOOTS: 15, "Signal Lost": 5, "Locked Wallet": 10, "Power Outage": 10,
             "Wanted": 1, "Say Cheese": 3}
FROZEN = {"Frozen I": 5, "Frozen II": 10}
LOSSES = {"Bankruptcy": 30, "Bankruptcy II": 50, "Hostile Takeover": 80}
INFLATION = {"Inflation I": 125, "Inflation II": 200}
OBJECTS = ("a leaf", "a bench", "a clock", "a blue sign", "a wheel", "a book",
           "a stone", "a flower", "a coin", "a water bottle", "a key", "a postcard")
AUTOMATIC = {"Curse Shield", "Quick Escape"}


def load_cards(path):
    deck = {}
    with path.open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            name, kind, description, tag, hide, rarity = (v.strip() for v in (
                row["Card name"], row["Type"], row["Effect or task"],
                row["Tag role"], row["Hide & Seek role"], row["Rarity"]))
            kind, tag, hide, rarity = (v.lower() for v in (kind, tag, hide, rarity))
            if (not name or name in deck or not description
                    or (rarity in {"task", "unassigned"} and kind != "task curse")
                    or (name in AUTOMATIC | set(TIMERS) | {"Borrowed Time", "Lucky Spin"} and kind != "bonus")
                    or (name == "Herculean Task" and kind != "curse")
                    or kind not in {"bonus", "curse", "task curse"}
                    or tag not in {"runner", "seeker", "any", "unavailable"}
                    or hide not in {"hider", "seeker", "any", "unavailable"}
                    or rarity not in {"common", "rare", "epic", "legendary", "uncommon", "task", "unassigned"}):
                raise ValueError(f"Invalid or duplicate card: {name}")
            deck[name] = dict(name=name, kind=kind, description=description,
                              tag=tag, hide=hide, rarity=rarity)
    return deck


DECK = load_cards(Path(__file__).with_name("cards.csv"))


def eligible(room, index, card):
    if card["name"] in room["disabled_cards"]:
        return False
    role = room["teams"][index]["role"]
    return role in ACTIVE and card[room["mode"]] in {"any", role}


def tasks(room, index):
    return [c for c in DECK.values() if c["kind"] == "task curse" and eligible(room, index, c)]


def valid_recipient(room, index, card):
    if not eligible(room, index, card):
        return False
    if card["name"] == "Herculean Task":
        return bool(tasks(room, index))
    if card["name"] == "Trojan Horse":
        return any(c["kind"] == "curse" and c["name"] != "Trojan Horse"
                   and valid_recipient(room, index, c) for c in DECK.values())
    if card["name"] == "Lucky Spin":
        return any(c["kind"] == "bonus" and c["name"] != "Lucky Spin"
                   and c["rarity"] in {"epic", "legendary"} and eligible(room, index, c)
                   for c in DECK.values())
    return True


def targets(room, me, card):
    if room["teams"][me]["role"] not in ACTIVE:
        return []
    if card["kind"] == "curse":
        return [i for i in range(len(room["teams"]))
                if i != me and valid_recipient(room, i, card)]
    if card["kind"] != "bonus" or not valid_recipient(room, me, card):
        return []
    if card["name"] == "Inside Information":
        return [i for i, t in enumerate(room["teams"]) if t["role"] == "seeker"]
    return [me]


def pool(room, me, spin):
    result = []
    for c in DECK.values():
        if c["kind"] == "task curse" or c["name"] in room["disabled_cards"]:
            continue
        if c["kind"] == "bonus":
            if spin and c["rarity"] not in {"epic", "legendary"}:
                continue
            if not spin and c["rarity"] == "legendary":
                continue
        if (valid_recipient(room, me, c) if spin else targets(room, me, c)):
            result.append(c)
    if spin and not any(c["kind"] == "bonus" for c in result):
        return []
    return result


def require(condition, message):
    if not condition:
        raise HTTPException(409, message)


def consume(t, name):
    t["inventory"][name] -= 1
    if not t["inventory"][name]:
        del t["inventory"][name]


def hand_size(t):
    return sum(count for name, count in t["inventory"].items() if name not in AUTOMATIC)


def notice_order(room):
    # Shared across popup types, including events created in the same millisecond.
    room["notice_order"] = room.get("notice_order", 0) + 1
    return room["notice_order"]


def record(room, me, target, card, current, action, *, acknowledge=False):
    msg = dict(card, order=notice_order(room), target=target, at=current, action=action, id=secrets.token_hex(8))
    msg["from"] = me
    msg["acknowledge"] = acknowledge
    room["effects"].append(msg)
    room["effects"] = room["effects"][-1000:]


def effect(t, name):
    return next((c for c in t["curses"] if c["name"] == name), None)


def on_task(t):
    return any(c["kind"] == "task curse" for c in t["curses"])


def restrictions(t):
    task = on_task(t)
    return dict(wallet=bool(effect(t, "Locked Wallet")), task=task,
                tickets=task or bool(effect(t, BOOTS)), power=bool(effect(t, "Power Outage")))


def inflation(t):
    return next((c for c in t["curses"] if c["name"] in INFLATION), None)


def ticket_percent(t):
    extra = inflation(t)
    return INFLATION[extra["name"]] if extra else 100


def prices(room, t, minutes=30):
    percent = ticket_percent(t)
    rates = room["rate_hundredths"]
    # A legacy flat fare represents 30 minutes. Round only the final total.
    if rates is None:
        result = {k: (v * percent + 99) // 100 for k, v in room["ticket_prices"].items()}
        bus_rate, scale = room["ticket_prices"]["bus"], 30
    else:
        result = {k: (v * minutes * percent + 9999) // 10000 for k, v in rates.items()}
        bus_rate, scale = rates.get("bus"), 100
    if bus_rate is not None and minutes in BUS_DISCOUNTS:
        fare = bus_rate * minutes * percent * (100 - BUS_DISCOUNTS[minutes])
        result["bus"] = (fare + scale * 10000 - 1) // (scale * 10000)
    return result


def expire(room, current):
    for i, t in enumerate(room["teams"]):
        for c in list(t["curses"]):
            if c["until"] and c["until"] <= current:
                if c["name"] == "Say Cheese":
                    record(room, i, i, DECK[c["name"]], current, "Photo deadline missed")
                t["curses"].remove(c)
            elif not eligible(room, i, c):
                t["curses"].remove(c)


def resolve_active(room, me, uid, action, current):
    t = room["teams"][me]
    c = next((c for c in t["curses"] if c["id"] == uid), None)
    require(c, "This curse is no longer active.")
    if action == "start":
        require(c["name"] in FROZEN, "Timer cannot be started.")
        if c["until"]:
            return  # A teammate already acknowledged this instance.
        c["until"] = current + FROZEN[c["name"]] * 60000
        c["started"] = current
        return
    require(c["kind"] == "task curse", "Only tasks can be marked complete.")
    t["curses"].remove(c)
    record(room, me, me, DECK[c["name"]], current, "Task confirmed complete")


def curse(room, me, target, card, current, *, trojan=False):
    receiver = room["teams"][target]
    reveal = (f"You have been given a trojan horse, your bonus concealed {card['name']} curse.\n\n"
              if trojan else "")
    if receiver["inventory"].get("Curse Shield"):
        consume(receiver, "Curse Shield")
        if reveal:
            card = dict(card, description=reveal + "Curse Shield blocked the curse.")
        record(room, me, target, hidden_result(card) if me == target else card, current, "Blocked by Curse Shield")
        return
    name = card["name"]
    action = "Cursed"
    if name in LOSSES:
        balance = receiver["tokens"]
        loss = balance * LOSSES[name] // 100
        receiver["tokens"] -= loss
        action = f"Lost {loss} tokens"
        if name == "Hostile Takeover" and me != target:
            room["teams"][me]["tokens"] += balance // 2
            action += f" / sender gained {balance // 2}"
    else:
        if name == "Herculean Task":
            card = secrets.choice(tasks(room, target)).copy()
            name = card["name"]
            if name == "The Alphabet":
                card["description"] += " Letter: " + secrets.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
            if name == "The Scavenger":
                card["description"] += " Find: " + ", ".join(secrets.SystemRandom().sample(OBJECTS, 3))
            receiver.update(transport="walk", motion=None)
            action = "Herculean Task"
        duration = DURATIONS.get(name, 0)
        receiver["curses"].append(dict(
            card, id=secrets.token_hex(12), until=current + duration * 60000 if duration else 0,
            source=me, since=current,
        ))
    if reveal:
        card = dict(card, description=reveal + card["description"])
    if name in FROZEN:
        card = dict(card, freeze_id=receiver["curses"][-1]["id"])
    if name == "Trojan Horse" and me == target:
        card = hidden_result(card)
        action = "Spin"
    record(room, me, target, card, current, action, acknowledge=name != "Trojan Horse")


def hidden_result(card):
    if card["name"] != "Trojan Horse":
        return card
    return dict(card, name="Mystery", description="No immediate effect.")


def trigger_trojan(room, me, current):
    t = room["teams"][me]
    trap = effect(t, "Trojan Horse")
    if trap:
        choices = [c for c in DECK.values() if c["kind"] == "curse"
                   and c["name"] != "Trojan Horse" and valid_recipient(room, me, c)]
        if choices:
            t["curses"].remove(trap)
            curse(room, me, me, secrets.choice(choices), current, trojan=True)


def award(room, me, card, spin, current):
    t = room["teams"][me]
    if spin and card["kind"] == "curse":
        curse(room, me, me, card, current)
    else:
        name = card["name"]
        require(name in AUTOMATIC or hand_size(t) < HAND_LIMIT, "Your team already holds five playable cards.")
        t["inventory"][name] = t["inventory"].get(name, 0) + 1
        record(room, me, me, card, current, "Won" if spin else "Kept")
        if card["kind"] == "bonus":
            trigger_trojan(room, me, current)


def spin_groups(choices):
    bonuses = [c for c in choices if c["kind"] == "bonus"]
    curses = [c for c in choices if c["kind"] == "curse"]
    return [group for group in (bonuses, curses) if group]


def rarity_groups(choices):
    groups = {}
    for card in choices:
        groups.setdefault(card["rarity"], []).append(card)
    return groups


def weighted_pick(choices):
    # Pick a rarity first. Adding another card to a tier does not increase its odds.
    groups = rarity_groups(choices)
    weights = [RARITY_WEIGHTS[k] for k in groups]
    rarity = secrets.SystemRandom().choices(list(groups), weights=weights, k=1)[0]
    return secrets.choice(groups[rarity])


def wheel_layout(choices):
    categories = spin_groups(choices)
    for category in categories:
        tiers = rarity_groups(category)
        total = sum(RARITY_WEIGHTS[k] for k in tiers)
        for rarity, tier in tiers.items():
            arc = 360 * RARITY_WEIGHTS[rarity] / (len(categories) * total * len(tier))
            for card in tier:
                yield card, arc


def spin_pick(choices):
    # Choose the category first so adding more curses cannot dilute bonus odds.
    groups = spin_groups(choices)
    return weighted_pick(groups[secrets.randbelow(len(groups))])


def offer(room, me, method, current):
    t = room["teams"][me]
    require(not t["offer"], "Choose your outstanding card first.")
    price = 0 if method == "lucky" else room["prices"][method]
    require(not price or not effect(t, "Locked Wallet"), "Locked Wallet prevents spending.")
    require(t["tokens"] >= price, "Not enough tokens.")
    choices = pool(room, me, method != "draw")
    require(len(choices) >= (2 if method == "draw" else 1), "Too few eligible cards.")
    first = weighted_pick(choices) if method == "draw" else spin_pick(choices)
    t["tokens"] -= price
    if method == "spin":
        if first["kind"] == "bonus" and first["name"] not in AUTOMATIC and hand_size(t) >= HAND_LIMIT:
            record(room, me, me, first, current, "Won")
            t["offer"] = dict(id=secrets.token_hex(12), order=notice_order(room), method="spin", cards=[first])
        else:
            award(room, me, first, True, current)
    else:
        if method == "draw":
            choices.remove(first)
        second = weighted_pick(choices) if method == "draw" else spin_pick(choices)
        t["offer"] = dict(id=secrets.token_hex(12), order=notice_order(room), method=method, cards=[first, second])
    if method == "spin":
        outcome = room["effects"][-1]
        if first["kind"] == "bonus":
            outcome = next(m for m in reversed(room["effects"]) if m["action"] == "Won")
        layout = list(wheel_layout(choices))
        slices = [dict(name=hidden_result(c)["name"], kind=c["kind"], degrees=arc)
                  for c, arc in layout]
        ordered = [c for c, arc in layout]
        return dict(slices=slices, index=ordered.index(first), outcome=hidden_result(outcome))


def discard(t, name):
    require(t["inventory"].get(name), "Card no longer owned.")
    consume(t, name)


def pick(room, me, offer_id, slot, current, replace=None, decline=False):
    t = room["teams"][me]
    pending = t["offer"]
    require(pending and pending["id"] == offer_id, "This offer has already changed.")
    require(slot < len(pending["cards"]), "Invalid selection.")
    if decline:
        require(pending["method"] != "lucky", "Choose a Lucky Spin outcome.")
        t["offer"] = None
        return
    card = pending["cards"][slot]
    spin = pending["method"] == "lucky"
    # Inventory cards can wait for a future role. A spin curse acts immediately.
    if spin:
        require(valid_recipient(room, me, card), "Your role changed. Refresh the offer.")
    require(card["name"] not in room["disabled_cards"], "Card disabled.")
    if replace is not None:
        require(not spin and replace not in AUTOMATIC and card["name"] not in AUTOMATIC
                and hand_size(t) == HAND_LIMIT, "Inventory changed. Check your cards.")
        discard(t, replace)
    award(room, me, card, spin, current)
    t["offer"] = None


def use(room, me, name, target, current, curse_id=None):
    t = room["teams"][me]
    require(not effect(t, "Power Outage"), "Power Outage prevents using cards.")
    require(name != "Golden Ticket" or not on_task(t), "Finish the transport task first.")
    require(t["inventory"].get(name) and name in DECK, "Card not owned.")
    card = DECK[name]
    require(target in targets(room, me, card), "Invalid team, role or game mode.")
    require(name not in AUTOMATIC, "This card triggers automatically.")
    if card["kind"] == "curse":
        curse(room, me, target, card, current)
    else:
        if name == "Cleanse":
            chosen = next((c for c in t["curses"] if c["id"] == curse_id), None)
            if curse_id is None:
                chosen = next(iter(t["curses"]), None)
            require(chosen, "No matching active curse.")
            t["curses"].remove(chosen)
        elif name == "Lucky Spin":
            offer(room, me, "lucky", current)
        elif name == "Borrowed Time":
            require(t["outside_since"] is not None, "Use while outside the zone.")
            t["extra_seconds"] += 300
        elif name in TIMERS:
            require(t["timers"].get(name, 0) <= current, "This effect is already active.")
            t["timers"][name] = current + TIMERS[name] * 60000
            if name == "Inside Information":
                t["watch"] = (target, room["teams"][target]["epoch"])
        record(room, me, me, card, current, "Used")
    consume(t, name)


def summary(room, me, current):
    t = room["teams"][me]
    pending = t["offer"]
    if pending and pending["method"] == "lucky" and t["role"] in ACTIVE and room["phase"] == "playing":
        for i, card in enumerate(pending["cards"]):
            if not valid_recipient(room, me, card):
                pending["cards"][i] = spin_pick(pool(room, me, True))
                pending["id"] = secrets.token_hex(12)
    if pending and pending["method"] == "lucky":
        pending = dict(pending, cards=[hidden_result(c) for c in pending["cards"]])
    if pending and pending["method"] != "lucky":
        pending = dict(pending, cards=[dict(c, automatic=c["name"] in AUTOMATIC) for c in pending["cards"]])
    spins = pool(room, me, True) if t["role"] in ACTIVE else []
    draws = pool(room, me, False) if t["role"] in ACTIVE else []
    groups = spin_groups(spins)
    return dict(
        hand_size=hand_size(t), hand_limit=HAND_LIMIT,
        draw_count=len(draws),
        draw_bonuses=sum(c["kind"] == "bonus" for c in draws),
        spin_bonus_percent=100 // len(groups) if groups and groups[0][0]["kind"] == "bonus" else 0,
        spin_count=len(spins), spin_curses=sum(c["kind"] == "curse" for c in spins),
        prices=room["prices"], offer=pending,
        restrictions=restrictions(t),
        curses=[c for c in t["curses"] if c["name"] != "Trojan Horse"],
        photos=[dict(id=k, team=v["team"], at=v["at"]) for k, v in room["card_photos"].items()
                if me in v["seekers"] and t["role"] == "seeker"],
        timers={k: v for k, v in t["timers"].items() if v > current},
        inventory=[dict(DECK[name], quantity=q, automatic=name in AUTOMATIC,
                        ready=(not effect(t, "Power Outage")
                               and t["timers"].get(name, 0) <= current
                               and (name != "Cleanse" or bool(t["curses"]))
                               and (name != "Borrowed Time" or t["outside_since"] is not None)
                               and (name != "Golden Ticket" or not on_task(t))
                               and (name != "Lucky Spin" or not pending)),
                        targets=targets(room, me, DECK[name]))
                   for name, q in t["inventory"].items()],
        messages=[m for m in room["effects"] if me in (m["from"], m["target"])
                  and not (m["name"] == "Trojan Horse" and me == m["target"]
                           and m["action"] in {"Cursed", "Blocked by Curse Shield"})][-30:],
    )
