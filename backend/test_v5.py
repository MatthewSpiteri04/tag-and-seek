import test_game as base
import main

TASK = dict(
    name="Landmark", type_key="find", description="Identify the harbour", reward=6
)
ITEM = dict(
    name="Freeze", kind="curse", description="Wait 30 seconds", type_key="wait", cost=1
)


class V5(base.unittest.TestCase):
    for method in (
        "setUp",
        "setup_room",
        "payload",
        "headers",
        "path",
        "state",
        "post",
        "send",
        "live",
        "start",
        "claim",
        "submit",
        "decision",
    ):
        locals()[method] = getattr(base.GameTests, method)

    def member(self, team):
        r = self.client.post(self.path("/join"), json=dict(team=team, player="Alex"))
        self.assertEqual(r.status_code, 200)
        self.tokens.append(r.json()["token"])
        self.send(4, epoch=0)

    def get(self, i, url):
        return self.client.get(self.path(url), headers=self.headers(i))

    def test_private_destinations_by_default(self):
        self.setup_room()
        self.start()
        self.live()
        state = self.state(0)
        self.assertEqual(state["other_destinations"], [])
        self.assertNotIn("Finish 2", str(state))
        self.assertEqual(state["destination"]["colour"], state["teams"][0]["colour"])

    def test_shared_destinations_for_every_role(self):
        self.setup_room(share_destinations=True)
        self.start()
        self.live()
        for me in range(self.n):
            state = self.state(me)
            goals = state["other_destinations"]
            self.assertEqual([g["index"] for g in goals], [i for i in range(self.n) if i != me])
            for goal in goals:
                i = goal["index"]
                self.assertEqual(goal["colour"], state["teams"][i]["colour"])
                self.assertEqual(goal["destination"], f"Finish {i+1}")
                self.assertAlmostEqual(goal["lat"], 40.74 + i * 0.001)

    def test_hide_never_shares_destinations(self):
        self.setup_room(mode="hide", share_destinations=True)
        state = self.state(0)
        self.assertFalse(state["share_destinations"])
        self.assertIsNone(state["destination"])
        self.assertEqual(state["other_destinations"], [])

    def test_share(self):
        self.setup_room(host_approval=False, challenges=[TASK], items=[ITEM])
        self.member(1)
        self.start()
        self.live()
        self.send(4, lat=41)
        self.assertEqual(self.state(4)["own_position"]["lat"], base.CENTER[0])
        self.assertEqual(
            self.post(
                4, "/challenges/submit", dict(challenge=0, note="Marsamxett")
            ).status_code,
            200,
        )
        self.assertEqual(self.state(1)["economy"]["tokens"], 6)
        self.assertEqual(
            self.post(1, "/challenges/submit", dict(challenge=0)).status_code, 409
        )
        self.assertEqual(self.post(1, "/cards/draw", dict(method="draw")).status_code, 200)
        self.assertEqual(self.state(4)["economy"]["tokens"], 1)
        offer = self.state(4)["economy"]["offer"]
        pick = dict(offer=offer["id"], slot=0)
        self.assertEqual(self.post(4, "/cards/pick", pick).status_code, 200)
        self.assertEqual(self.post(1, "/cards/pick", pick).status_code, 409)
        self.assertEqual(self.state(1)["economy"]["inventory"][0]["name"], offer["cards"][0]["name"])
        self.assertEqual(
            self.get(3, "/updates").json()["entries"][0]["note"], "Marsamxett"
        )

    def test_public(self):
        self.setup_room(public_logs=True, items=[ITEM], starting_tokens=2)
        self.start()
        self.live()
        self.post(1, "/shop/buy", dict(item=0))
        self.assertNotIn("Freeze", str(self.state(3)["logs"]))

    def test_stray(self):
        self.setup_room(challenges=[TASK])
        self.member(1)
        self.start()
        self.live()
        self.send(4, lat=40.7203)
        for i in range(15):
            self.time += 20000
            self.send(1)
            self.send(4, lat=40.7203)
        self.assertEqual(self.state(4)["role"], "runner")
        self.time += 1
        self.assertEqual(self.state(4)["role"], "eliminated")
        self.assertEqual(self.state(1)["role"], "runner")
        self.assertIn("Alex", str(self.state(3)["alerts"]))
        self.assertEqual(
            self.post(4, "/challenges/submit", dict(challenge=0)).status_code, 403
        )

    def test_return(self):
        self.setup_room()
        self.member(1)
        self.start()
        self.live()
        self.send(4, lat=40.7203)
        self.assertIsNotNone(self.state(4)["away_since"])
        self.time += 1000
        self.send(4)
        self.assertIsNone(self.state(4)["away_since"])

    def test_missing_and_promotion(self):
        self.setup_room()
        self.member(1)
        self.start()
        self.live()
        self.send(4)
        self.time += 599999
        for i in [0, 2, 3, 4]:
            self.send(i)
        self.assertEqual(self.state(1)["role"], "runner")
        self.time += 1
        self.assertTrue(self.state(1)["teams"][1]["members"][0]["offline"])
        self.assertTrue(self.state(4)["teams"][1]["members"][1]["leader"])
        self.assertEqual(self.state(4)["role"], "runner")
        self.assertIn("10 minutes", str(self.state(0)["alerts"]))
        self.time += 1000
        self.send(1)
        self.assertTrue(self.state(4)["teams"][1]["members"][0]["leader"])

    def test_disconnect_only_runner(self):
        self.setup_room(active=1, seekers=1)
        self.start()
        self.live()
        self.time += 599000
        self.send(1)
        self.time += 2000
        self.assertEqual(self.state(1)["phase"], "playing")
        self.assertTrue(self.state(0)["teams"][0]["members"][0]["offline"])
        self.send(0)
        self.assertEqual(self.state(0)["role"], "runner")
        self.assertTrue(self.state(0)["teams"][0]["gps_ready"])

    def test_timeout_sweep(self):
        self.setup_room()
        self.start()
        self.live()
        self.time += 600000
        main.advance(main.ROOMS[self.code], self.time)
        s = self.state(0)
        self.assertEqual(len(s["alerts"]), 4)
        self.assertEqual(s["phase"], "playing")
        self.time += 1000
        self.assertEqual(self.send(0).status_code, 200)
        restored = self.state(0)
        self.assertEqual(restored["role"], "runner")
        self.assertFalse(restored["teams"][0]["members"][0]["offline"])
        self.assertTrue(restored["teams"][0]["members"][0]["ready"])

    def test_veto(self):
        self.setup_room()
        self.member(2)
        self.start()
        self.live()
        key = self.claim(2, 0)
        self.assertEqual(self.decision(4, key, False).status_code, 200)
        self.assertEqual(self.state(0)["pending_count"], 0)
        self.assertEqual(self.get(0, "/updates/" + key + "/photo").status_code, 200)

    def test_pdf(self):
        self.setup_room(challenges=[TASK])
        self.start()
        self.live()
        self.assertEqual(self.get(0, "/report.pdf").status_code, 409)
        self.assertEqual(self.client.get(self.path("/updates")).status_code, 401)
        self.post(
            1,
            "/challenges/submit",
            dict(challenge=0, note="Ġgantija & Għarb", photo=base.PHOTO),
        )
        self.assertEqual(self.state(0)["latest_update"]["status"], "approved")
        key = self.claim(2, 0)
        for i in [0, 1, 3]:
            self.decision(i, key)
        self.time += 1000
        self.send(2, 40.742, -73.99)
        r = self.get(0, "/report.pdf")
        self.assertEqual(r.status_code, 200)
        self.assertTrue(r.content.startswith(b"%PDF"))
        self.assertIn(b"/Subtype /Image", r.content)
        self.assertEqual(len(self.get(3, "/updates").json()["entries"]), 2)
        self.assertEqual(self.client.get(self.path("/report.pdf")).status_code, 401)

    def test_colours(self):
        self.setup_room(active=1, seekers=31)
        self.assertEqual(len(set(t["colour"] for t in self.state(0)["teams"])), 32)
        data = self.payload()
        for t in data["teams"]:
            t["colour"] = 0
        self.assertEqual(self.client.post("/rooms", json=data).status_code, 400)
