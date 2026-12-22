"""Exercise SSH validation/cleanup without accessing a VM or using credentials."""
import json
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / 'pipeline.sh'


class PipelineTests(unittest.TestCase):
    def run_pipeline(self, changes=None, fail=False):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            log = root / 'commands.jsonl'
            command = '''#!/usr/bin/env python3
import json,os,pathlib,sys
with open(os.environ['COMMAND_LOG'],'a') as out:
 out.write(json.dumps([pathlib.Path(sys.argv[0]).name,*sys.argv[1:]])+'\\n')
if pathlib.Path(sys.argv[0]).name=='ssh':
 if 'mktemp -d' in sys.argv[-1]: print('/tmp/extractpdf4j-release.1234ABCD')
 if 'remote-deploy.sh' in sys.argv[-1] and os.environ.get('FAIL_DEPLOY')=='1': sys.exit(7)
'''
            for name in ('ssh', 'scp', 'curl'):
                file = root / name
                file.write_text(command)
                file.chmod(0o755)
            (root / 'deploy-bundle.tar.gz').write_bytes(b'fixture')
            env = dict(os.environ, PATH=str(root)+os.pathsep+os.environ['PATH'],
                       COMMAND_LOG=str(log), OCI_SSH_HOST='192.0.2.10', OCI_SSH_USER='ubuntu',
                       OCI_SSH_PRIVATE_KEY='FAKE-TEST-KEY',
                       OCI_SSH_KNOWN_HOSTS='192.0.2.10 ssh-ed25519 FAKE-TEST-PUBLIC-KEY',
                       OCI_API_DOMAIN='api.example.test', GITHUB_SHA='a'*40,
                       FAIL_DEPLOY='1' if fail else '0')
            env.update(changes or {})
            result = subprocess.run(['bash', str(SCRIPT)], cwd=root, env=env,
                                    capture_output=True, text=True, timeout=10)
            calls = [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []
            return result, calls

    def test_deploy_pins_host_and_removes_key(self):
        result, calls = self.run_pipeline()
        self.assertEqual(0, result.returncode, result.stderr)
        ssh = next(call for call in calls if call[0] == 'ssh')
        self.assertIn('StrictHostKeyChecking=yes', ssh)
        self.assertIn('BatchMode=yes', ssh)
        self.assertIn('IdentitiesOnly=yes', ssh)
        self.assertTrue(any(arg.startswith('UserKnownHostsFile=') for arg in ssh))
        key = pathlib.Path(ssh[ssh.index('-i')+1])
        self.assertFalse(key.exists(), 'Temporary private key must be removed')
        self.assertTrue(any(call[0] == 'scp' for call in calls))
        self.assertTrue(any("rm -rf -- '/tmp/extractpdf4j-release." in call[-1] for call in calls))

    def test_failed_deploy_still_cleans_up(self):
        result, calls = self.run_pipeline(fail=True)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(any(call[0] == 'curl' for call in calls))
        ssh = next(call for call in calls if call[0] == 'ssh')
        self.assertFalse(pathlib.Path(ssh[ssh.index('-i')+1]).exists())
        self.assertTrue(any("rm -rf -- '/tmp/extractpdf4j-release." in call[-1] for call in calls))

    def test_untrusted_arguments_rejected_before_ssh(self):
        for changes in ({'OCI_SSH_HOST': '-oProxyCommand=bad'},
                        {'OCI_SSH_USER': 'ubuntu;bad'}, {'OCI_SSH_PORT': '0'},
                        {'OCI_API_DOMAIN': 'api.test;bad'},
                        {'OCI_ALLOWED_ORIGINS': "https://example.test'bad"},
                        {'GITHUB_SHA': 'master'}, {'OCI_SSH_KNOWN_HOSTS': ''}):
            with self.subTest(changes=changes):
                result, calls = self.run_pipeline(changes)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual([], calls)


if __name__ == '__main__':
    unittest.main()
