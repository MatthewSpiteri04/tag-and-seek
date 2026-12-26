import base64, io, unittest
from unittest.mock import patch
from fastapi.testclient import TestClient
from PIL import Image
import main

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
        for i in range(self.n):
            if i != seeker:
                r = self.decision(i, id)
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

    def test_voting_reject_by_anyone_timeout_and_unanimous(self):
        self.setup_room()
        self.start()
        self.live()
        id = self.claim(2, 0)
        self.assertEqual(len(self.state(3)["review_claims"]), 1)
        self.assertEqual(self.state(3)["review_claims"][0]["votes"], 1)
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
        self.decision(0, id)
        self.time += 299999
        self.assertEqual(self.state(2)["pending_count"], 1)
        self.time += 1
        s = self.state(2)
        self.assertEqual(s["role"], "runner")
        self.assertEqual(self.points(s, 2), 1)
        self.assertEqual(s["pending_count"], 0)
        self.assertEqual(self.decision(1, id).status_code, 409)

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
        for i in (0, 1, 3):
            self.decision(i, id1)
        s = self.state(0)
        self.assertEqual(self.roles(s, "runner"), [1, 2])
        self.assertEqual([p["index"] for p in s["runner_positions"]], [1])
        for i in (0, 1, 2):
            self.decision(i, id2)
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

    def test_economy_purchase_send_and_host_challenge(self):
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
        self.assertEqual(self.post(1, "/shop/buy", {"item": 0}).status_code, 409)
        self.assertEqual(
            self.post(
                1, "/challenges/submit", {"challenge": 0, "note": "done"}
            ).status_code,
            200,
        )
        self.assertEqual(self.state(2)["economy"]["challenge_claims"], [])
        self.assertEqual(
            self.post(
                2, "/challenges/decision", {"team": 1, "challenge": 0, "accept": True}
            ).status_code,
            403,
        )
        self.assertEqual(
            self.post(
                0, "/challenges/decision", {"team": 1, "challenge": 0, "accept": True}
            ).status_code,
            200,
        )
        self.assertEqual(self.state(1)["economy"]["tokens"], 8)
        self.assertEqual(
            self.post(
                0, "/challenges/decision", {"team": 1, "challenge": 0, "accept": True}
            ).status_code,
            409,
        )
        self.assertEqual(self.post(1, "/shop/buy", {"item": 0}).status_code, 200)
        self.assertEqual(self.state(1)["economy"]["tokens"], 4)
        self.assertEqual(
            self.post(1, "/shop/use", {"item": 0, "target": 1}).status_code, 400
        )
        self.assertEqual(
            self.post(1, "/shop/use", {"item": 0, "target": 2}).status_code, 200
        )
        self.assertEqual(self.state(1)["economy"]["inventory"], [])
        self.assertEqual(
            self.state(2)["economy"]["messages"][0]["type_key"], "manual_curse"
        )
        self.assertEqual(self.state(3)["economy"]["messages"], [])
        self.assertEqual(
            self.post(1, "/shop/use", {"item": 0, "target": 2}).status_code, 409
        )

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
        for i in (0, 1, 3):
            self.assertEqual(self.decision(i, id).status_code, 200)
        s = self.state(0)
        self.assertEqual(s["phase"], "finished")
        self.assertEqual(s["winning_teams"], [1])
        self.assertEqual(s["teams"][2]["score"]["catch"], 1)

    def test_lobby_expires_at_configured_end(self):
        self.setup_room(ends_at=self.time + 30000)
        self.time += 30000
        self.assertEqual(self.state(0)["phase"], "cancelled")

    def test_leave_cancels(self):
        self.setup_room()
        self.start()
        self.post(1, "/leave")
        self.assertEqual(self.state(0)["phase"], "cancelled")


if __name__ == "__main__":
    unittest.main(verbosity=2)
