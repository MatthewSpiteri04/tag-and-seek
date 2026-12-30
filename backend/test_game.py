import base64, io, unittest
from unittest.mock import patch
from fastapi.testclient import TestClient
from PIL import Image
import main
import cards

img = Image.new("RGB", (128, 128), (34, 125, 155))
buf = io.BytesIO()
img.save(buf, "JPEG")
PHOTO = base64.b64encode(buf.getvalue()).decode("ascii")
CENTER = (40.72, -74.0)


class GameTests(unittest.TestCase):
    def setUp(self):
        main.ROOMS.clear()
        self.client = TestClient(main.app)
        self.time = 1_800_000_000_000
        self.clock = patch("main.now", lambda: self.time)
        self.clock.start()
        self.addCleanup(self.clock.stop)

    def payload(self, mode="tag", active=2, seekers=2, rule="eliminate", **kwargs):
        n = active + seekers
        teams = [
            (
                dict(
                    name=f"Team {i+1}",
                    destination=f"Finish {i+1}",
                    lat=40.74 + i * 0.001,
                    lon=-73.99,
                )
                if mode == "tag"
                else {"name": f"Team {i+1}"}
            )
            for i in range(n)
        ]
        body = dict(
            mode=mode,
            teams=teams,
            active_count=active,
            seeker_count=seekers,
            head_start_seconds=15,
            hide_action=rule,
            initial_active=list(range(active)),
            ends_at=self.time + 3600000,
        )
        if mode == "hide":
            body["zone"] = dict(
                lat=CENTER[0],
                lon=CENTER[1],
                start_radius_m=1000,
                stages=[dict(at=self.time + 60000, radius_m=500, grace_seconds=30)],
                reveal_seconds=10,
                remove_seconds=30,
            )
        body.update(kwargs)
        return body

    def setup_room(self, mode="tag", active=2, seekers=2, rule="eliminate", **kwargs):
        self.n = active + seekers
        self.config = self.payload(mode, active, seekers, rule, **kwargs)
        r = self.client.post("/rooms", json=self.config)
        self.assertEqual(r.status_code, 200, r.text)
        j = r.json()
        self.code = j["state"]["code"]
        self.tokens = [j["token"]]
        for i in range(1, self.n):
            r = self.client.post(self.path("/join"), json={"team": i})
            self.assertEqual(r.status_code, 200, r.text)
            self.tokens.append(r.json()["token"])

    def path(self, suffix):
        return "/rooms/" + self.code + suffix

    def headers(self, i):
        return {"Authorization": "Bearer " + self.tokens[i]}

    def state(self, i):
        return self.client.get(self.path("/state"), headers=self.headers(i)).json()

    def post(self, i, endpoint, data=None):
        return self.client.post(self.path(endpoint), headers=self.headers(i), json=data)

    def send(self, i, lat=CENTER[0], lon=CENTER[1], epoch=None):
        if epoch is None:
            epoch = self.state(i)["role_epoch"]
        return self.post(
            i,
            "/location",
            {
                "lat": lat,
                "lon": lon,
                "accuracy": 7,
                "captured_at": self.time,
                "role_epoch": epoch,
            },
        )

    def start(self):
        for i in range(self.n):
            self.assertEqual(self.send(i, epoch=0).status_code, 200)
        r = self.post(0, "/start")
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    def live(self):
        self.time += 16000
        for i in range(self.n):
            self.send(i)

    def submit(self, seeker, target, photo=PHOTO, epochs=None):
        s = self.state(seeker)
        a, b = epochs if epochs else (s["role_epoch"], s["teams"][target]["role_epoch"])
        return self.post(
            seeker,
            "/catch",
            {
                "target": target,
                "seeker_epoch": a,
                "target_epoch": b,
                "photo": photo,
                "captured_at": self.time,
            },
        )

    def claim(self, seeker, target):
        r = self.submit(seeker, target)
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()["pending_catch"]["id"]

    def decision(self, i, id, accept=True):
        return self.post(i, "/catch/decision", {"id": id, "accept": accept})

    def confirmed(self, seeker, target):
        id = self.claim(seeker, target)
        r = self.decision((seeker + 1) % self.n, id)
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    def roles(self, s, role):
        return [t["index"] for t in s["teams"] if t["role"] == role]

    def points(self, s, i):
        return s["teams"][i]["points"]

    def test_counts_manual_random_and_auth(self):
        self.setup_room("tag", active=2, seekers=3)
        self.assertEqual(self.client.get(self.path("/state")).status_code, 401)
        self.assertEqual(self.post(1, "/start").status_code, 403)
        self.assertEqual(self.post(0, "/start").status_code, 409)
        slots = self.client.get(self.path("/slots")).json()
        self.assertEqual(slots["active_count"], 2)
        self.assertEqual(slots["teams"][0]["initial_role"], "runner")
        self.assertEqual(self.roles(self.start(), "runner"), [0, 1])
        self.setup_room("hide", active=5, seekers=1, initial_active=None)
        self.assertEqual(len(self.roles(self.start(), "hider")), 5)

    def test_32_slots_and_24_hour_grace(self):
        self.setup_room(
            "tag",
            active=31,
            seekers=1,
            head_start_seconds=86400,
            ends_at=self.time + 2 * main.DAY,
        )
        s = self.start()
        self.assertEqual(len(s["teams"]), 32)
        self.assertEqual(s["phase"], "head_start")
        self.assertEqual(s["head_start_until"] - self.time, main.DAY)
        body = self.payload(head_start_seconds=86401, ends_at=self.time + 2 * main.DAY)
        self.assertEqual(self.client.post("/rooms", json=body).status_code, 422)

    def test_validation(self):
        body = self.payload("hide")
        body["active_count"] = 3
        self.assertEqual(self.client.post("/rooms", json=body).status_code, 400)
        body = self.payload("hide")
        body["zone"]["stages"].append(
            dict(at=self.time + 65000, radius_m=200, grace_seconds=30)
        )
        self.assertEqual(self.client.post("/rooms", json=body).status_code, 400)
        body = self.payload("hide")
        body["zone"]["remove_seconds"] = 5
        self.assertEqual(self.client.post("/rooms", json=body).status_code, 400)
        body = self.payload("hide", scoring=dict(distance_enabled=True))
        self.assertEqual(self.client.post("/rooms", json=body).status_code, 400)

    def test_first_rejection_and_unanswered_timeout(self):
        self.setup_room()
        self.start()
        self.live()
        id = self.claim(2, 0)
        self.assertEqual(len(self.state(3)["review_claims"]), 1)
        self.assertEqual(self.state(3)["review_claims"][0]["votes"], 0)
        self.assertEqual(
            self.client.get(self.path("/catch/" + id + "/photo")).status_code, 401
        )
        self.assertTrue(
            self.client.get(
                self.path("/catch/" + id + "/photo"), headers=self.headers(1)
            ).json()["photo"]
        )
        self.assertEqual(self.decision(2, id).status_code, 409)
        self.assertEqual(self.decision(3, id, False).status_code, 200)
        self.assertEqual(self.points(self.state(2), 2), 0)
        self.assertEqual(
            self.client.get(
                self.path("/catch/" + id + "/photo"), headers=self.headers(1)
            ).status_code,
            404,
        )
        id = self.claim(2, 0)
        self.time += 299999
        self.assertEqual(self.state(2)["pending_count"], 1)
        self.time += 1
        s = self.state(2)
        self.assertEqual(s["role"], "runner")
        self.assertEqual(self.points(s, 2), 1)
        self.assertEqual(s["pending_count"], 0)
        self.assertEqual(self.decision(1, id).status_code, 409)

    def test_first_decision_wins_in_both_modes(self):
        from concurrent.futures import ThreadPoolExecutor
        for mode in ("tag", "hide"):
            with self.subTest(mode=mode):
                self.setup_room(mode)
                self.start()
                self.live()
                key = self.claim(2, 0)
                self.assertFalse(self.state(2)["review_claims"][0]["can_vote"])
                self.assertEqual(self.decision(2, key).status_code, 409)
                with ThreadPoolExecutor(2) as pool:
                    votes = [pool.submit(self.decision, i, key, accept)
                             for i, accept in [(1, True), (3, False)]]
                    approved, rejected = [v.result().status_code for v in votes]
                self.assertEqual(sorted([approved, rejected]), [200, 409])
                for i in range(self.n):
                    self.assertEqual(self.state(i)["review_claims"], [])
                expected = "approved" if approved == 200 else "rejected"
                self.assertEqual(self.state(0)["latest_update"]["status"], expected)
                self.assertEqual(self.decision(0, key).status_code, 409)

    def test_popup_order_for_simultaneous_events(self):
        self.setup_room()
        self.start()
        self.live()
        self.claim(2, 0)
        eco = self.cast("Frozen I")
        self.claim(3, 1)
        first, second = self.state(1)["review_claims"]
        self.assertLess(first["order"], eco["messages"][-1]["order"])
        self.assertLess(eco["messages"][-1]["order"], second["order"])

    def test_tag_multiple_runners_and_seekers_visibility(self):
        self.setup_room(seekers_visible=True)
        self.start()
        self.assertEqual(self.state(2)["runner_positions"], [])
        self.live()
        self.assertEqual(
            {p["index"] for p in self.state(2)["runner_positions"]}, {0, 1}
        )
        self.assertEqual([p["index"] for p in self.state(2)["seeker_positions"]], [3])
        self.assertEqual(self.state(0)["seeker_positions"], [])
        id1 = self.claim(2, 0)
        id2 = self.claim(3, 1)
        self.assertEqual(self.decision(0, id1).status_code, 200)
        s = self.state(0)
        self.assertEqual(self.roles(s, "runner"), [1, 2])
        self.assertEqual([p["index"] for p in s["runner_positions"]], [1])
        self.assertEqual(self.decision(0, id2).status_code, 200)
        self.assertEqual(self.roles(self.state(0), "runner"), [2, 3])

    def test_tag_proximity_stale_epoch_and_win(self):
        self.setup_room()
        self.start()
        self.live()
        self.time += 1000
        self.send(2, lat=41)
        self.assertEqual(self.submit(2, 0).status_code, 409)
        self.time += 1000
        self.send(2)
        self.assertEqual(
            self.submit(2, 0, photo="not-a-valid-image-aa").status_code, 400
        )
        self.assertEqual(self.submit(2, 0, epochs=(999, 1)).status_code, 409)
        self.confirmed(2, 0)
        d = self.state(2)["destination"]
        self.time += 1000
        self.send(2, d["lat"], d["lon"], epoch=1)
        self.assertEqual(self.state(2)["winning_teams"], [])
        self.send(2, d["lat"], d["lon"])
        self.assertEqual(self.state(2)["winning_teams"], [2])

    def test_scoring_config_duration_and_distance(self):
        self.setup_room(
            scoring=dict(
                catch_enabled=False,
                time_enabled=True,
                time_points=2,
                time_interval_seconds=10,
                distance_enabled=True,
                distance_max_points=100,
                distance_step_m=100,
                distance_deduction=3,
            )
        )
        self.start()
        self.live()
        s = self.state(0)
        self.assertEqual(s["teams"][0]["score"]["time"], 2)
        self.confirmed(2, 0)
        self.assertEqual(self.state(2)["teams"][2]["score"]["catch"], 0)
        d = self.state(2)["destination"]
        self.time += 10000
        self.send(2, d["lat"], d["lon"])
        s = self.state(2)
        self.assertEqual(s["teams"][2]["distance_remaining_m"], 0)
        self.assertEqual(s["teams"][2]["score"]["distance"], 100)
        self.assertEqual(s["teams"][0]["score"]["time"], 2)
        self.assertEqual(s["teams"][2]["score"]["time"], 2)

    def test_stage_grace_shrink_and_catches_disabled(self):
        self.setup_room("hide")
        self.start()
        self.live()
        self.assertEqual(self.state(2)["runner_positions"], [])
        self.time += 44000
        self.assertEqual(self.state(0)["phase"], "head_start")
        self.assertEqual(self.state(0)["zone"]["radius_m"], 1000)
        self.time += 15000
        self.assertEqual(self.state(0)["zone"]["radius_m"], 750)
        for i in range(self.n):
            self.send(i)
        self.assertEqual(self.submit(2, 0).status_code, 409)
        self.time += 15000
        self.assertEqual(self.state(0)["zone"]["radius_m"], 500)
        self.assertEqual(self.state(0)["phase"], "playing")
        for i in range(self.n):
            self.send(i)
        self.assertEqual(self.submit(2, 0).status_code, 200)

    def test_outside_reveal_everyone_then_convert(self):
        self.setup_room("hide", rule="convert")
        self.start()
        self.live()
        self.time += 1000
        self.send(0, lat=40.75)
        self.assertEqual(self.state(0)["reveal_seconds_remaining"], 10)
        self.time += 10000
        self.send(0, lat=40.75)
        for i in (1, 2, 3):
            self.assertEqual(
                [p["index"] for p in self.state(i)["revealed_positions"]], [0]
            )
        self.assertTrue(self.state(0)["own_revealed"])
        self.time += 20000
        self.send(0, lat=40.75)
        self.assertEqual(self.state(0)["role"], "seeker")
        self.assertEqual(self.state(1)["revealed_positions"], [])
        self.assertEqual(self.points(self.state(2), 2), 0)

    def test_outside_reset_on_return_and_grace(self):
        self.setup_room("hide")
        self.start()
        self.live()
        self.time += 1000
        self.send(0, lat=40.75)
        self.time += 10000
        self.send(0)
        self.assertFalse(self.state(0)["own_revealed"])
        self.time += 33000
        self.send(0, lat=40.75)
        self.assertIsNone(self.state(0)["outside_seconds_remaining"])
        self.assertEqual(self.state(0)["phase"], "head_start")

    def test_hide_eliminate_and_convert(self):
        for rule in ("eliminate", "convert"):
            self.setup_room("hide", active=2, seekers=1, rule=rule)
            self.start()
            self.live()
            self.confirmed(2, 0)
            self.assertEqual(
                self.state(0)["role"], "eliminated" if rule == "eliminate" else "seeker"
            )
            self.assertEqual(self.points(self.state(2), 2), 1)
            self.confirmed(2, 1)
            s = self.state(2)
            self.assertEqual(s["phase"], "finished")
            self.assertEqual(
                s["winning_teams"], [2] if rule == "eliminate" else [0, 1, 2]
            )

    def test_game_end_pending_reviews_and_duration_freeze(self):
        self.setup_room(
            ends_at=self.time + 30000,
            scoring=dict(time_enabled=True, time_interval_seconds=10),
        )
        self.start()
        self.live()
        id = self.claim(2, 0)
        self.time += 14000
        s = self.state(0)
        self.assertEqual(s["phase"], "ending")
        self.assertEqual(s["teams"][0]["score"]["time"], 3)
        self.time += 300000
        s = self.state(0)
        self.assertEqual(s["phase"], "finished")
        self.assertEqual(s["teams"][0]["score"]["time"], 3)
        self.assertEqual(s["teams"][2]["score"]["catch"], 1)
        self.assertEqual(s["winning_teams"], [0, 1])

    def test_hide_deadline_survivor(self):
        z = dict(
            lat=CENTER[0],
            lon=CENTER[1],
            start_radius_m=1000,
            stages=[],
            reveal_seconds=10,
            remove_seconds=30,
        )
        self.setup_room("hide", ends_at=self.time + 30000, zone=z)
        self.start()
        self.live()
        self.time += 14000
        self.assertEqual(self.state(0)["winning_teams"], [0, 1])

    def test_no_direct_purchase_and_automatic_challenge(self):
        self.setup_room(
            starting_tokens=3,
            items=[
                dict(
                    name="Custom card",
                    kind="curse",
                    type_key="manual_curse",
                    description="Agree on a rule",
                    cost=4,
                )
            ],
            challenges=[
                dict(name="Task", type_key="manual", description="Show host", reward=5)
            ],
        )
        self.start()
        self.live()
        self.assertEqual(self.post(1, "/shop/buy", {"item": 0}).status_code, 404)
        self.assertEqual(
            self.post(
                1, "/challenges/submit", {"challenge": 0, "note": "done"}
            ).status_code,
            200,
        )
        self.assertEqual(self.state(2)["economy"]["challenge_claims"], [])
        self.assertEqual(self.state(1)["economy"]["tokens"], 8)
        self.assertEqual(self.state(2)["latest_update"]["status"], "approved")
        self.assertEqual(self.post(1, "/challenges/submit", {"challenge": 0}).status_code, 409)
        self.assertEqual(self.state(1)["economy"]["tokens"], 8)
        self.assertEqual(self.post(1, "/shop/buy", {"item": 0}).status_code, 404)
        self.assertEqual(self.state(1)["economy"]["tokens"], 8)
        self.assertEqual(self.state(1)["economy"]["inventory"], [])

    def grant(self, index, name):
        main.ROOMS[self.code]["teams"][index]["inventory"][name] = 1

    def play_card(self, index, name, target=None, status=200):
        result = self.post(index, "/cards/use", dict(
            name=name, target=index if target is None else target))
        self.assertEqual(result.status_code, status, result.text)
        return result.json()

    def test_card_draw_and_replay(self):
        self.setup_room(starting_tokens=9, draw_price=4)
        self.start()
        self.live()
        with patch("cards.weighted_pick", side_effect=lambda pool: next((c for c in pool if c["name"] == "Inflation I"), pool[0])):
            eco = self.post(1, "/cards/draw", dict(method="draw")).json()["economy"]
        self.assertEqual(eco["tokens"], 5)
        offer = eco["offer"]
        self.assertNotEqual(*offer["cards"])
        self.assertEqual(offer["cards"][0]["kind"], "curse")
        self.assertEqual(self.post(1, "/cards/draw", dict(method="spin")).status_code, 409)
        self.assertIsNone(self.state(2)["economy"]["offer"])
        pick = dict(offer=offer["id"], slot=0)
        self.assertEqual(self.post(2, "/cards/pick", pick).status_code, 409)
        self.assertEqual(self.post(1, "/cards/pick", pick).status_code, 200)
        self.assertEqual(self.post(1, "/cards/pick", pick).status_code, 409)
        self.play_card(1, "Inflation I", status=409)
        self.play_card(1, "Inflation I", 2)
        self.assertEqual(self.state(2)["economy"]["messages"][-1]["action"], "Cursed")
        self.assertFalse(self.state(3)["economy"]["messages"])
        self.play_card(1, "Inflation I", 2, 409)

    @patch("cards.secrets.randbelow", return_value=1)
    def test_spin_and_shield(self, _category):
        self.setup_room(starting_tokens=6, spin_price=3)
        self.start()
        self.live()
        self.grant(1, "Curse Shield")
        with patch("cards.weighted_pick", side_effect=lambda pool: next((c for c in pool if c["name"] == "Inflation I"), pool[0])):
            for action in ("Blocked by Curse Shield", "Cursed"):
                response = self.post(1, "/cards/draw", dict(method="spin")).json()
                wheel = response["wheel"]
                self.assertEqual(wheel["slices"][wheel["index"]]["kind"], "curse")
                eco = response["economy"]
                self.assertEqual(eco["messages"][-1]["action"], action)
                self.assertFalse(eco["inventory"])
        self.assertEqual(eco["tokens"], 0)
        self.assertEqual(self.post(1, "/cards/draw", dict(method="spin")).status_code, 409)

    @patch("cards.secrets.randbelow", return_value=0)
    def test_lucky_spin_and_golden_ticket(self, _category):
        self.setup_room()
        self.start()
        self.live()
        self.grant(1, "Lucky Spin")
        with patch("cards.weighted_pick", side_effect=lambda pool: next(c for c in pool if c["name"] == "Golden Ticket")):
            offer = self.play_card(1, "Lucky Spin")["economy"]["offer"]
        self.assertEqual(len(offer["cards"]), 2)
        self.post(1, "/cards/pick", dict(offer=offer["id"], slot=1))
        self.ticket("car", "select", 409)
        self.ticket("car", "buy", 400)
        self.play_card(1, "Golden Ticket", 2, 409)
        self.assertEqual(self.play_card(1, "Golden Ticket")["economy"]["transport"], "golden ticket")
        for mode in ("car", "ferry", "train", "metro", "bus", "tram"):
            self.assertEqual(self.ticket(mode, "select")["transport"], "golden ticket")
        self.assertEqual(self.state(1)["economy"]["tokens"], 0)

    def test_visibility_cards_and_swap(self):
        self.setup_room()
        self.start()
        self.live()
        for name in ("Ghost Mode", "Inside Information", "Sixth Sense"):
            self.grant(1, name)
        self.grant(2, "Quick Escape")
        self.grant(2, "Radar Pulse")
        result = self.play_card(1, "Sixth Sense")
        self.assertTrue(result["seeker_nearby"])
        self.assertFalse(result["card_positions"])
        self.play_card(1, "Inside Information", 0, 409)
        result = self.play_card(1, "Inside Information", 2)
        self.assertEqual([p["index"] for p in result["card_positions"]], [2])
        self.play_card(1, "Ghost Mode")
        result = self.play_card(2, "Radar Pulse")
        self.assertEqual([p["index"] for p in result["runner_positions"]], [0])
        self.assertEqual({p["index"]: p["same_role"] for p in result["card_positions"]},
                         {0: False, 3: True})
        self.assertIsNotNone(self.state(1)["own_position"])
        self.confirmed(2, 1)
        self.assertEqual(self.state(2)["own_protected_until"], self.time + 22500)
        self.assertFalse(self.state(1)["economy"]["timers"])
        self.grant(1, "Ghost Mode")
        self.play_card(1, "Ghost Mode", status=409)

    def test_card_range_and_expiry(self):
        self.setup_room(ends_at=self.time + 7200000)
        self.start()
        self.live()
        self.time += 1000
        self.send(2, 40.7224)
        self.send(3, 40.725)
        for name in ("Golden Ticket", "Ghost Mode", "Sixth Sense", "Radar Pulse"):
            self.grant(1, name)
            result = self.play_card(1, name)
        self.assertFalse(result["seeker_nearby"])
        self.assertEqual({p["index"] for p in result["card_positions"]}, {0, 2})
        self.ticket("ferry", "select")
        self.time += 60000
        self.send(1)
        self.send(2)
        self.assertFalse(self.state(1)["card_positions"])
        self.assertTrue(self.state(1)["seeker_nearby"])
        self.time += 240000
        self.send(1)
        self.assertEqual([p["index"] for p in self.state(2)["runner_positions"]], [1])
        self.time += 3300000
        eco = self.state(1)["economy"]
        self.assertFalse(eco["timers"])
        self.assertEqual(eco["transport"], "walk")

    def test_borrowed_time_only_outside(self):
        self.setup_room("hide")
        self.start()
        self.live()
        self.grant(1, "Ghost Mode")
        self.play_card(1, "Ghost Mode", status=409)
        self.grant(1, "Borrowed Time")
        self.play_card(1, "Borrowed Time", status=409)
        self.time += 1000
        self.send(1, 40.75)
        self.assertEqual(self.play_card(1, "Borrowed Time")["outside_seconds_remaining"], 330)
        self.time += 31000
        self.send(1, 40.75)
        self.assertEqual(self.state(1)["role"], "hider")

    def test_task_chain_and_recipient_rules(self):
        self.setup_room()
        self.start()
        self.live()
        def card(name, kind):
            return dict(name=name, kind=kind, rarity="legendary", tag="runner",
                        hide="unavailable", description="Test")
        extra = {"Herculean Task": card("Herculean Task", "curse"),
                 "Trial": card("Trial", "task curse"), "Prize": card("Prize", "bonus")}
        with patch.dict(cards.DECK, extra), patch("cards.secrets.choice", return_value=extra["Trial"]):
            room = main.ROOMS[self.code]
            spin = [c["name"] for c in cards.pool(room, 1, True)]
            draw = [c["name"] for c in cards.pool(room, 2, False)]
            self.assertNotIn("Trial", spin + draw)
            self.assertIn("Prize", spin)
            self.assertNotIn("Prize", draw)
            self.assertIn("Herculean Task", draw)
            self.grant(2, "Herculean Task")
            self.play_card(2, "Herculean Task", 3, 409)
            self.play_card(2, "Herculean Task", 1)
            self.assertEqual(self.state(1)["economy"]["messages"][-1]["name"], "Trial")

    def cast(self, name, target=1, sender=2):
        self.grant(sender, name)
        self.play_card(sender, name, target)
        return self.state(target)["economy"]

    def test_configured_costs_and_inflation(self):
        self.setup_room(starting_tokens=50, ticket_prices=dict(tram=7), spin_price=4, draw_price=8)
        self.start()
        self.live()
        eco = self.cast("Inflation I")
        self.assertEqual(eco["ticket_prices"]["tram"], 9)
        self.assertEqual(eco["prices"], dict(spin=4, draw=8))
        self.cast("Inflation II")
        stale = dict(quoted_price=7, mode="tram", action="buy")
        self.assertEqual(self.post(1, "/shop/ticket", stale).status_code, 409)
        self.assertEqual(self.ticket("tram", "buy")["tokens"], 41)
        self.assertEqual(self.ticket("tram", "buy")["tokens"], 27)
        self.assertEqual(self.ticket("tram", "buy")["tokens"], 20)
        self.cast(cards.BOOTS)
        self.ticket("tram", "buy", 409)
        self.ticket("tram", "activate")
        self.cast("Locked Wallet")
        for method in ("spin", "draw"):
            self.assertEqual(self.post(1, "/cards/draw", dict(method=method)).status_code, 409)
        self.time += 600000
        self.ticket("tram", "buy", 409)
        self.assertEqual(self.post(1, "/cards/draw", dict(method="draw")).json()["economy"]["tokens"], 12)
        self.time += 300000
        self.assertEqual(self.ticket("tram", "buy")["tokens"], 5)

    def test_financial_curses(self):
        self.setup_room(starting_tokens=100, spin_price=10)
        self.start()
        self.live()
        self.assertEqual(self.cast("Hostile Takeover")["tokens"], 20)
        self.assertEqual(self.state(2)["economy"]["tokens"], 150)
        self.assertEqual(self.cast("Bankruptcy")["tokens"], 14)
        self.assertEqual(self.cast("Bankruptcy II")["tokens"], 7)
        with patch("cards.spin_pick", return_value=cards.DECK["Hostile Takeover"]):
            eco = self.post(0, "/cards/draw", dict(method="spin")).json()["economy"]
        self.assertEqual(eco["tokens"], 18)

    def test_power_outage_and_cleanse(self):
        self.setup_room()
        self.start()
        self.live()
        self.cast("Power Outage")
        self.grant(1, "Cleanse")
        self.grant(1, "Inflation I")
        self.play_card(1, "Cleanse", status=409)
        self.play_card(1, "Inflation I", 3, 409)
        self.time += 600000
        self.cast("Inflation I")
        uid = self.cast("Locked Wallet")["curses"][-1]["id"]
        result = self.post(1, "/cards/use", dict(name="Cleanse", target=1, curse_id=uid))
        self.assertEqual([c["name"] for c in result.json()["economy"]["curses"]], ["Inflation I"])

    @patch("cards.secrets.randbelow", return_value=0)
    def test_hidden_trap_and_eligible_random_curse(self, _category):
        self.setup_room(starting_tokens=20)
        self.start()
        self.live()
        self.assertNotIn("Trojan Horse", str(self.cast("Trojan Horse")))
        def choose(pool):
            names = [c["name"] for c in pool]
            self.assertNotIn("Wanted", names)
            self.assertNotIn("Signal Lost", names)
            self.assertFalse(any(c["kind"] == "task curse" for c in pool))
            return cards.DECK["Cleanse" if "Cleanse" in names else "Locked Wallet"]
        with patch("cards.spin_pick", return_value=cards.DECK["Cleanse"]), patch("cards.secrets.choice", side_effect=choose):
            response = self.post(1, "/cards/draw", dict(method="spin")).json()
        self.assertNotIn("Trojan Horse", str(response))
        self.assertIn("your bonus concealed Locked Wallet curse.", response["economy"]["messages"][-1]["description"])
        self.assertTrue(response["economy"]["restrictions"]["wallet"])
        self.assertIsNone(cards.effect(main.ROOMS[self.code]["teams"][1], "Trojan Horse"))
        self.play_card(1, "Cleanse")

    def test_frozen_warns_only_on_reliable_active_motion(self):
        self.setup_room()
        self.start()
        self.live()
        eco = self.cast("Frozen I")
        self.assertTrue(eco["messages"][-1]["acknowledge"])
        self.time += 15000
        self.send(1, 40.7205)
        self.assertFalse(self.state(1)["economy"]["movement_flags"])
        self.assertEqual(eco["messages"][-1]["freeze_id"], eco["curses"][0]["id"])
        body = dict(action="start", uid=eco["messages"][-1]["freeze_id"])
        first = self.post(1, "/cards/curse", body).json()["economy"]["curses"][0]
        self.assertEqual(first["until"], self.time + 300000)
        self.time += 45000
        again = self.post(1, "/cards/curse", body).json()["economy"]["curses"][0]
        self.assertEqual(again["until"], first["until"])
        self.send(1)
        self.assertFalse(self.state(1)["economy"]["movement_flags"])
        self.time += 15000
        self.send(1, 40.7205)
        flags = self.state(0)["economy"]["movement_flags"]
        self.assertTrue(flags[-1]["frozen"])
        self.assertFalse(self.state(1)["economy"]["movement_flags"])
        self.assertFalse(self.state(2)["economy"]["movement_flags"])
        self.time += 15000
        self.send(1)
        self.assertEqual(self.state(0)["economy"]["movement_flags"], flags)

    def test_hand_limit_and_lucky_slot(self):
        self.setup_room(starting_tokens=50)
        self.start()
        self.live()
        team = main.ROOMS[self.code]["teams"][1]
        team["inventory"].update({"Radar Pulse": 3, "Inflation I": 1, "Lucky Spin": 1,
                                  "Curse Shield": 2, "Quick Escape": 1})
        with patch("cards.spin_pick", return_value=cards.DECK["Golden Ticket"]):
            pending = self.post(1, "/cards/draw", dict(method="spin")).json()["economy"]["offer"]
        choice = dict(offer=pending["id"], slot=0)
        self.assertEqual(self.post(1, "/cards/pick", choice).status_code, 409)
        self.assertEqual(self.post(1, "/cards/pick", dict(choice, replace="Inflation I")).status_code, 200)
        self.assertNotIn("Inflation I", team["inventory"])
        self.assertEqual(self.post(1, "/cards/pick", dict(choice, replace="Radar Pulse")).status_code, 409)
        pending = self.post(1, "/cards/draw", dict(method="draw")).json()["economy"]["offer"]
        self.assertEqual(self.post(1, "/cards/pick", dict(offer=pending["id"], slot=1, decline=True)).status_code, 200)
        self.assertEqual(self.post(1, "/cards/discard", dict(name="Curse Shield")).status_code, 200)
        self.assertEqual(team["inventory"]["Curse Shield"], 1)
        with patch("cards.spin_pick", return_value=cards.DECK["Golden Ticket"]):
            eco = self.play_card(1, "Lucky Spin")["economy"]
        self.assertEqual(eco["hand_size"], 4)
        result = self.post(1, "/cards/pick", dict(offer=eco["offer"]["id"], slot=0))
        self.assertEqual(result.json()["economy"]["hand_size"], 5)

    def test_draw_same_kind_and_weighted_wheel(self):
        self.setup_room(starting_tokens=50)
        self.start()
        self.live()
        def bonus(pool):
            return next(c for c in pool if c["kind"] == "bonus")
        with patch("cards.weighted_pick", side_effect=bonus):
            offer = self.post(1, "/cards/draw", dict(method="draw")).json()["economy"]["offer"]
        self.assertEqual([c["kind"] for c in offer["cards"]], ["bonus", "bonus"])
        self.assertNotEqual(*[c["name"] for c in offer["cards"]])
        layout = list(cards.wheel_layout(cards.pool(main.ROOMS[self.code], 1, True)))
        self.assertAlmostEqual(sum(arc for c, arc in layout), 360)
        for tier, weight in (("common", 55), ("rare", 25), ("epic", 15), ("legendary", 5)):
            self.assertAlmostEqual(sum(arc for c, arc in layout if c["kind"] == "curse"
                                       and c["rarity"] == tier), 1.8 * weight)

    def test_bus_bundles(self):
        self.setup_room(ticket_rates={"bus": 1}, starting_tokens=100)
        self.start()
        self.live()
        options = self.state(1)["economy"]["bus_options"]
        self.assertEqual([(o["minutes"], o["price"]) for o in options], [(10, 10), (20, 18), (30, 26)])
        body = dict(mode="bus", action="buy", minutes=15)
        self.assertEqual(self.post(1, "/shop/ticket", body).status_code, 400)
        self.cast("Inflation I")
        body.update(minutes=20, quoted_price=23)
        self.assertEqual(self.post(1, "/shop/ticket", body).json()["economy"]["tokens"], 77)
        result = self.post(1, "/shop/ticket", dict(mode="bus", action="activate", minutes=20))
        self.assertEqual(result.json()["economy"]["tickets"]["bus"]["until"], self.time + 1200000)

    def test_frozen_safe_start(self):
        self.setup_room()
        self.start()
        self.live()
        for name, minutes in cards.FROZEN.items():
            curse = self.cast(name)["curses"][-1]
            self.assertEqual(curse["until"], 0)
            self.time += 60000
            body = dict(action="start", uid=curse["id"])
            self.assertEqual(self.post(2, "/cards/curse", body).status_code, 409)
            result = self.post(1, "/cards/curse", body).json()
            self.assertEqual(result["economy"]["curses"][0]["until"], self.time + minutes * 60000)
            repeated = self.post(1, "/cards/curse", body).json()
            self.assertEqual(repeated["economy"]["curses"][0]["until"], self.time + minutes * 60000)
            self.time += minutes * 60000
            self.assertFalse(self.state(1)["economy"]["curses"])

    def test_task_enforces_transport_lock(self):
        self.setup_room(starting_tokens=50)
        self.start()
        self.live()
        self.ticket("tram", "buy")
        self.grant(1, "Golden Ticket")
        self.play_card(1, "Golden Ticket")
        self.ticket("car", "select")
        with patch("cards.secrets.choice", side_effect=[cards.DECK["The Alphabet"], "B"]):
            eco = self.cast("Herculean Task")
        self.assertEqual(eco["transport"], "walk")
        task = eco["curses"][0]
        self.assertIn("Letter: B", task["description"])
        self.ticket("car", "select", 409)
        self.ticket("tram", "activate", 409)
        self.ticket("tram", "buy", 409)
        body = dict(action="complete", uid=task["id"])
        self.assertEqual(self.post(2, "/cards/curse", body).status_code, 409)
        self.assertEqual(self.post(1, "/cards/curse", body).status_code, 200)
        self.ticket("car", "select")
        with patch("cards.secrets.choice", return_value=cards.DECK["The Scavenger"]):
            task = self.cast("Herculean Task")["curses"][0]
        self.assertEqual(len(set(task["description"].split("Find: ")[1].split(", "))), 3)

    def test_say_cheese_scope_and_deadline(self):
        self.setup_room(public_logs=True)
        self.start()
        self.live()
        uid = self.cast("Say Cheese")["curses"][0]["id"]
        body = dict(uid=uid, action="photo", photo=PHOTO)
        self.assertEqual(self.post(0, "/cards/curse", body).status_code, 409)
        self.assertEqual(self.post(1, "/cards/curse", body).status_code, 200)
        self.assertEqual(self.post(1, "/cards/curse", body).status_code, 409)
        for i in range(4):
            path = self.path("/cards/photos/" + uid)
            self.assertEqual(self.client.get(path, headers=self.headers(i)).status_code, 200 if i >= 2 else 404)
        self.assertEqual(self.client.get(self.path("/updates/" + uid + "/photo"),
                                         headers=self.headers(0)).status_code, 404)
        body["uid"] = self.cast("Say Cheese")["curses"][0]["id"]
        self.time += 180000
        self.assertEqual(self.post(1, "/cards/curse", body).status_code, 409)

    def test_signal_lost_hides_radar_opponents(self):
        self.setup_room()
        self.start()
        self.live()
        self.grant(2, "Radar Pulse")
        self.play_card(2, "Radar Pulse")
        self.cast("Signal Lost", 2, 1)
        result = self.state(2)
        self.assertFalse(result["runner_positions"])
        self.assertEqual([p["index"] for p in result["card_positions"]], [3])
        self.time += 300000
        self.send(1)
        self.assertTrue(self.state(2)["runner_positions"])

    def test_hide_only_curses(self):
        self.setup_room("hide")
        self.start()
        self.live()
        self.cast("Tick Tock")
        self.assertIn("quarter", self.state(3)["economy"]["messages"][-1]["description"])
        self.assertFalse(self.state(3)["revealed_positions"])
        self.cast("Wanted")
        self.assertEqual(self.state(3)["revealed_positions"][0]["index"], 1)
        self.assertFalse(self.state(0)["revealed_positions"])
        self.time += 60000
        self.send(1)
        self.assertFalse(self.state(3)["revealed_positions"])

    def ticket(self, mode, action, status=200):
        response = self.post(1, "/shop/ticket", dict(mode=mode, action=action))
        self.assertEqual(response.status_code, status, response.text)
        if status == 200:
            return response.json()["economy"]

    def test_spin_distribution_in_both_modes(self):
        for mode in ("tag", "hide"):
            self.setup_room(mode, starting_tokens=50)
            self.start()
            self.live()
            for team in (1, 2):
                room = main.ROOMS[self.code]
                choices = cards.pool(room, team, True)
                for category, expected in enumerate(("bonus", "curse")):
                    with patch("cards.secrets.randbelow", return_value=category) as roll:
                        self.assertEqual(cards.spin_pick(choices)["kind"], expected)
                        roll.assert_called_once_with(2)
                with patch("cards.secrets.randbelow", return_value=0):
                    result = self.post(team, "/cards/draw", dict(method="spin")).json()
                self.assertEqual(result["economy"]["spin_bonus_percent"], 50)
                slices = result["wheel"]["slices"]
                for kind in ("bonus", "curse"):
                    self.assertAlmostEqual(sum(c["degrees"] for c in slices if c["kind"] == kind), 180)
                self.grant(team, "Lucky Spin")
                with patch("cards.secrets.randbelow", side_effect=[1, 0]):
                    offered = self.play_card(team, "Lucky Spin")["economy"]["offer"]
                self.assertEqual([c["kind"] for c in offered["cards"]], ["curse", "bonus"])

    def test_minute_ticket_inventory_and_billing(self):
        self.setup_room(ticket_rates={"metro": 0.15, "bus": 1.50}, starting_tokens=20)
        self.start()
        self.live()
        def ride(action, minutes, expected=200, **extra):
            result = self.post(1, "/shop/ticket", dict(
                mode="metro", action=action, minutes=minutes, **extra))
            self.assertEqual(result.status_code, expected, result.text)
            if expected == 200:
                return result.json()["economy"]
        self.assertEqual(ride("buy", 10, quoted_price=2)["tokens"], 18)
        self.cast("Inflation I")
        ride("buy", 20, 409, quoted_price=3)
        self.assertEqual(ride("buy", 20, quoted_price=4)["tokens"], 14)
        self.assertEqual(ride("buy", 20)["tokens"], 11)
        ride("activate", 50, 409)
        data = ride("activate", 20)
        self.assertEqual(data["tickets"]["metro"]["durations"], {"10": 1, "20": 1})
        self.assertEqual(data["tickets"]["metro"]["until"], self.time + 1200000)
        ride("activate", 10, 409)
        self.time += 1200000
        self.assertEqual(self.state(1)["economy"]["transport"], "walk")
        self.assertEqual(ride("activate", 10)["tickets"]["metro"]["until"], self.time + 600000)
        ride("buy", 500, 409)
        self.assertEqual(self.state(1)["economy"]["tokens"], 11)

    def test_disabled_modes_and_golden_ticket(self):
        self.setup_room(ticket_rates={}, starting_tokens=50)
        self.start()
        self.live()
        for action in ("buy", "activate", "select"):
            body = dict(mode="metro", action=action)
            if action != "select":
                body["minutes"] = 20
            self.assertEqual(self.post(1, "/shop/ticket", body).status_code, 409)
        self.grant(1, "Golden Ticket")
        self.play_card(1, "Golden Ticket")
        self.ticket("metro", "select")
        self.ticket("metro", "buy", 409)

    def test_minute_rate_validation(self):
        for rates in ({"bus": -1}, {"bus": 0.001}, {"car": 1}, {"bus": 100001}):
            self.assertEqual(self.client.post("/rooms", json=self.payload(ticket_rates=rates)).status_code, 422)
        self.setup_room(ticket_rates={"tram": 0})
        self.start()
        self.live()
        for invalid in (0, -2, 1.5, 10081, True):
            body = dict(action="buy", mode="tram", minutes=invalid)
            self.assertEqual(self.post(1, "/shop/ticket", body).status_code, 422)
        self.ticket("tram", "buy", 400)
        body = dict(action="buy", mode="tram", minutes=15)
        self.assertEqual(self.post(1, "/shop/ticket", body).json()["economy"]["tokens"], 0)

    def test_ticket_inventory_and_independent_expiry(self):
        prices = dict(bus=2, metro=3, train=4, tram=1)
        self.setup_room(starting_tokens=10, ticket_prices=prices)
        self.ticket("metro", "buy", 409)
        self.start()
        self.live()
        balance = 10
        for mode, price in prices.items():
            balance -= price
            self.assertEqual(self.ticket(mode, "buy")["tokens"], balance)
        self.ticket("bus", "buy", 409)
        self.ticket("bus", "select", 409)
        bus = self.ticket("bus", "activate")["tickets"]["bus"]
        self.assertEqual(bus["quantity"], 0)
        self.ticket("bus", "activate", 409)
        self.time += 60000
        self.ticket("metro", "activate")
        self.ticket("walk", "select")
        self.assertEqual(self.ticket("bus", "select")["tickets"]["bus"], bus)
        self.time = bus["until"]
        self.assertEqual(self.state(1)["economy"]["transport"], "walk")
        self.ticket("bus", "select", 409)
        self.assertEqual(self.ticket("metro", "select")["transport"], "metro")

    def test_movement_flags_are_private_and_ticket_specific(self):
        self.setup_room(starting_tokens=20, public_logs=True)
        self.start()
        self.live()
        def travel(step):
            for i in range(4):
                self.time += 15000
                self.send(1, 40.7 + i * step)
            return self.state(0)["economy"]["movement_flags"]

        self.assertEqual(len(travel(.002)), 1)
        self.assertEqual(len(self.state(0)["economy"]["movement_flags"]), 1)
        self.assertFalse(self.state(2)["economy"]["movement_flags"])
        self.ticket("bus", "buy")
        self.ticket("bus", "activate")
        self.assertEqual(len(travel(.002)), 1)
        self.assertIn("bus ticket", travel(.006)[-1]["text"])
        self.ticket("train", "buy")
        self.ticket("train", "activate")
        self.assertEqual(len(travel(.006)), 2)

    def test_metro_gap_and_expiry(self):
        self.setup_room(starting_tokens=5)
        self.start()
        self.live()
        self.ticket("metro", "buy")
        self.ticket("metro", "activate")
        self.time += 610000
        self.assertFalse(self.state(1)["teams"][1]["members"][0]["offline"])
        seeker = self.state(2)
        self.assertEqual([p["index"] for p in seeker["metro_positions"]], [1])
        self.assertFalse(seeker["runner_positions"])
        self.assertFalse(self.state(0)["metro_positions"])
        self.send(1, 40.82)
        self.assertFalse(self.state(2)["metro_positions"])
        self.assertFalse(self.state(1)["economy"]["movement_flags"])
        self.time += 1200000
        self.assertTrue(self.state(1)["teams"][1]["members"][0]["offline"])

    def test_motion_status_and_transport_outage(self):
        self.setup_room(starting_tokens=10)
        self.start()
        self.live()
        self.time += 15000
        self.send(1)
        self.assertEqual(self.state(2)["teams"][1]["travel"], dict(state="stationary", mode="walk"))
        self.assertNotIn("travel", self.state(0)["teams"][1])
        self.ticket("bus", "buy")
        self.ticket("bus", "activate")
        self.time += 1000
        self.send(1)
        self.time += 15000
        self.send(1, 40.721)
        self.assertEqual(self.state(1)["teams"][1]["travel"], dict(state="moving", mode="bus"))
        self.time += 15000
        self.send(1, 40.721)
        self.assertEqual(self.state(2)["teams"][1]["travel"], dict(state="stationary", mode="bus"))
        self.time += 610000
        s = self.state(2)
        self.assertEqual(s["teams"][1]["travel"]["state"], "signal_lost")
        self.assertFalse(s["teams"][1]["members"][0]["offline"])
        self.assertEqual(s["transit_positions"][0]["index"], 1)
        self.assertFalse(s["runner_positions"])
        self.send(1, 41.1)
        self.assertFalse(self.state(2)["transit_positions"])
        self.assertEqual(self.state(1)["teams"][1]["travel"]["state"], "checking")
        self.assertFalse(self.state(0)["economy"]["movement_flags"])
        self.grant(1, "Ghost Mode")
        self.play_card(1, "Ghost Mode")
        self.assertNotIn("travel", self.state(2)["teams"][1])

    def test_empty_card_pools_do_not_charge(self):
        catalog = self.client.get("/health?catalog=true").json()["cards"]
        self.assertEqual(len(catalog), len(cards.DECK))
        self.assertEqual(self.client.post("/rooms", json=self.payload(
            disabled_cards=["invalid"])).status_code, 400)
        self.setup_room(starting_tokens=10, disabled_cards=list(cards.DECK))
        self.start()
        self.live()
        for method in ("spin", "draw"):
            self.assertEqual(self.post(1, "/cards/draw", dict(method=method)).status_code, 409)
        eco = self.state(1)["economy"]
        self.assertEqual((eco["tokens"], eco["spin_count"], eco["draw_count"]), (10, 0, 0))
        self.grant(1, "Ghost Mode")
        self.play_card(1, "Ghost Mode", status=409)
        self.grant(1, "Inflation II")
        self.play_card(1, "Inflation II", 2, 409)

    def test_draw_pairs_and_dependent_cards(self):
        allowed = {"Golden Ticket", "Inflation I", "Herculean Task"}
        self.setup_room(starting_tokens=20, disabled_cards=list(set(cards.DECK) - allowed))
        self.start()
        self.live()
        eco = self.state(1)["economy"]
        self.assertEqual(eco["draw_count"], 2)
        self.assertEqual(eco["spin_bonus_percent"], 50)
        result = self.post(1, "/cards/draw", dict(method="draw")).json()
        self.assertEqual({c["name"] for c in result["economy"]["offer"]["cards"]},
                         {"Golden Ticket", "Inflation I"})

    def test_single_category_pools(self):
        for allowed, chance in [
            ({"Inflation I", "Inflation II", "Lucky Spin"}, 0),
            ({"Golden Ticket", "Radar Pulse"}, 100),
        ]:
            self.setup_room(starting_tokens=20, disabled_cards=list(set(cards.DECK) - allowed))
            self.start()
            self.live()
            self.assertEqual(self.state(1)["economy"]["spin_bonus_percent"], chance)
            spin = self.post(1, "/cards/draw", dict(method="spin"))
            self.assertEqual(spin.status_code, 200 if chance else 409)
            result = self.post(1, "/cards/draw", dict(method="draw")).json()["economy"]
            self.assertEqual(result["tokens"], 10 if chance else 15)
            self.assertEqual({c["name"] for c in result["offer"]["cards"]}, allowed - {"Lucky Spin"})

    def test_tag_finish_radius(self):
        self.setup_room()
        self.start()
        self.live()
        d = self.state(1)["destination"]
        for metres, phase in [(21, "playing"), (19, "finished")]:
            self.time += 1000
            self.send(1, d["lat"] + metres / 111195, d["lon"])
            self.assertEqual(self.state(0)["phase"], phase)

    def test_early_tag_win_preserves_other_photo_review(self):
        self.setup_room()
        self.start()
        self.live()
        id = self.claim(2, 0)
        d = self.state(1)["destination"]
        self.time += 1000
        self.send(1, d["lat"], d["lon"])
        self.assertEqual(self.state(0)["phase"], "ending")
        self.assertEqual(self.state(3)["pending_count"], 1)
        self.assertEqual(self.decision(1, id).status_code, 200)
        s = self.state(0)
        self.assertEqual(s["phase"], "finished")
        self.assertEqual(s["winning_teams"], [1])
        self.assertEqual(s["teams"][2]["score"]["catch"], 1)

    def test_lobby_expires_at_configured_end(self):
        self.setup_room(ends_at=self.time + 30000)
        self.time += 30000
        self.assertEqual(self.state(0)["phase"], "cancelled")

    def test_leave_withdraws_only_that_team(self):
        self.setup_room()
        self.start()
        self.live()
        self.post(1, "/leave")
        self.assertEqual(self.state(0)["phase"], "playing")
        self.assertEqual(self.state(1)["role"], "eliminated")
        self.post(0, "/leave")
        self.assertEqual(self.state(2)["phase"], "finished")


if __name__ == "__main__":
    unittest.main(verbosity=2)
