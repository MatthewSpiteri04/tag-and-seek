import json
from pathlib import Path
import unittest
from fastapi.testclient import TestClient
import main


class Presets(unittest.TestCase):
    def test_import_examples(self):
        for file in (Path(__file__).parent.parent / "presets").glob("*.json"):
            config = json.loads(file.read_text())
            at = main.now()
            config["ends_at"] = at + 1000 * config.pop("duration_seconds")
            for stage in config.get("zone", {}).get("stages", []):
                stage["at"] = at + 1000 * stage.pop("after_seconds")
            with TestClient(main.app) as client:
                result = client.post("/rooms", json=config)
                self.assertEqual(result.status_code, 200, result.text)
                self.assertEqual(result.json()["state"]["mode"], config["mode"])
