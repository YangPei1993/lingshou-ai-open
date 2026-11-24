#!/usr/bin/env python3
"""运行真实验收 CLI，检查 V4/V5、ZIP 以及失败边界。"""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

CHECKER = Path(__file__).with_name("check-report.py")


class ReportChecks(unittest.TestCase):
    def run_report(self, schema=5, zipped=False, **overrides):
        summary = dict(schema=schema, elapsedBudgetMs=7_200_000, requestedMinutes=120,
                       finished=True, status="DURATION_REACHED", observedTransitions=120,
                       timeBucketsMs={"EXPLORING": 7_200_000})
        summary.update(overrides)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / ("report.zip" if zipped else "summary.json")
            if zipped:
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr("summary.json", json.dumps(summary))
            else:
                path.write_text(json.dumps(summary))
            return subprocess.run([sys.executable, str(CHECKER), str(path)], capture_output=True, text=True)

    def test_v4_and_v5_json_and_zip(self):
        for schema in (4, 5):
            for zipped in (False, True):
                with self.subTest(schema=schema, zipped=zipped):
                    result = self.run_report(schema, zipped)
                    self.assertEqual(result.returncode, 0, result.stderr)

    def test_unknown_version_rejected(self):
        self.assertEqual(self.run_report(6).returncode, 2)

    def test_v5_does_not_bypass_endurance_requirements(self):
        for fields in (dict(finished=False), dict(observedTransitions=0),
                       dict(timeBucketsMs={"EXPLORING": 1000}), dict(elapsedBudgetMs=1000)):
            with self.subTest(fields=fields):
                self.assertEqual(self.run_report(**fields).returncode, 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)
