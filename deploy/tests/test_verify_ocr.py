import os
import pathlib
import subprocess
import tempfile
import unittest

HELPER = pathlib.Path(__file__).resolve().parents[1] / "remote-deploy-verify.sh"

class VerifyOcrTest(unittest.TestCase):
    def check(self, kind):
        with tempfile.TemporaryDirectory() as tmp:
            fake = pathlib.Path(tmp) / "curl"
            fake.write_text("""#!/usr/bin/env python3
import json, os, sys
kind=os.environ["FIXTURE"]
if sys.argv[-1].endswith("/modes"):
 print(json.dumps(["STREAM"] if kind=="legacy" else ["STREAM", "OCR"]))
elif kind=="empty":
 print(json.dumps({"mode":"OCR","document":{"pages":[{}],"text":""}}))
else:
 print(json.dumps({"mode":"OCR","document":{"pages":[{}],"text":"Salary credit 26250.00"}}))
""")
            fake.chmod(0o755)
            return subprocess.run(["bash", "-c", 'set -euo pipefail; source "$1"; verify_unified_ocr http://127.0.0.1:8080', "test", str(HELPER)],
                capture_output=True, env={**os.environ,"PATH":tmp+os.pathsep+os.environ["PATH"],"FIXTURE":kind}, timeout=10)
    def test_accepts_correct_ocr_and_rejects_legacy_or_empty(self):
        self.assertEqual(0,self.check("correct").returncode)
        self.assertNotEqual(0,self.check("legacy").returncode)
        self.assertNotEqual(0,self.check("empty").returncode)

if __name__=="__main__":unittest.main()
