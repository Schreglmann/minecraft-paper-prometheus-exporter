#!/usr/bin/env python3
"""Interrupt the smoke runner after Paper starts and verify loopback listener cleanup."""
import argparse
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import smoke


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--paper-jar', required=True)
    parser.add_argument('--mojang-jar')
    parser.add_argument('--accept-eula', action='store_true', required=True)
    parser.add_argument('--hard-kill', action='store_true', help='Kill Python; wait for the real 150+10 s watchdog')
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix='paper-metrics-abort-'))
    env = dict(os.environ, TMPDIR=str(root))
    launch = [sys.executable, str(Path(__file__).with_name('smoke.py')), '--accept-eula', '--paper-jar', args.paper_jar]
    if args.mojang_jar:
        launch += ['--mojang-jar', args.mojang_jar]
    with (root / 'runner.log').open('w') as log, subprocess.Popen(
        launch, env=env, stdout=log, stderr=subprocess.STDOUT,
    ) as runner:
        def ready():
            logs = list(root.glob('paper-metrics-81-*/console.log'))
            if logs:
                text = logs[0].read_text(errors='replace')
                if 'Done (' in text:
                    return logs[0]
            return None

        try:
            server_log = smoke.wait_for(ready, seconds=100, process=runner)
        finally:
            if runner.poll() is None:
                if args.hard_kill:
                    runner.kill()
                else:
                    runner.terminate()
            try:
                runner.wait(timeout=20)
            except subprocess.TimeoutExpired:
                runner.kill()
                raise
        expected = -9 if args.hard_kill else 130
        smoke.require(runner.returncode == expected, f'Smoke runner did not report interruption: {runner.returncode}')
    text = server_log.read_text(errors='replace')
    ports = re.findall(r'(?:Starting Minecraft server on 127\.0\.0\.1:|http://127\.0\.0\.1:)(\d+)', text)
    smoke.require(len(ports) == 2, 'Expected exactly two loopback listeners in the log')
    def closed(port):
        with socket.socket() as sock:
            sock.settimeout(1)
            return sock.connect_ex(('127.0.0.1', int(port))) != 0

    if args.hard_kill:
        # A dead runner cannot run its finally clause. The independent watchdog must stop Java.
        smoke.require(not all(closed(port) for port in ports), 'Paper stopped before watchdog test')
        smoke.wait_for(lambda: all(closed(port) for port in ports), seconds=163)
        print(f'PASS: independent watchdog closed both ports after SIGKILL of runner; logs: {root}')
    else:
        smoke.require('[PaperMetrics] Disabling PaperMetrics' in text, 'Plugin shutdown not recorded')
        smoke.require(all(closed(port) for port in ports), 'A loopback listener remains open')
        print(f'PASS: SIGTERM stopped Paper cleanly, both ports closed; logs: {root}')


if __name__ == '__main__':
    main()
