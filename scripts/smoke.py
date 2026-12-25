#!/usr/bin/env python3
"""Run only on an isolated local lab instance. Never points at an existing world."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

PAPER_SHA = '4fb4350f1b0f19aab3b0f0467b7f0c2607b2d14f4b2920b8605eef35b2c28e20'
PAPER_URL = f'https://fill-data.papermc.io/v1/objects/{PAPER_SHA}/paper-26.4.1-81.jar'
ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def wait_for(check, *, seconds=20, process=None):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        result = check()
        if result:
            return result
        if process is not None and process.poll() is not None:
            raise AssertionError(f'Paper exited early: {process.returncode}')
        time.sleep(0.25)
    raise AssertionError('Condition not reached before timeout')


def response(port, path, method='GET'):
    request = urllib.request.Request(f'http://127.0.0.1:{port}{path}', method=method)
    try:
        result = urllib.request.urlopen(request, timeout=2)
    except urllib.error.HTTPError as error:
        result = error
    with result:
        return result.code, result.headers, result.read().decode('utf-8')


def checks(port, command):
    status, headers, body = response(port, '/metrics')
    require(status == 200 and 'version=0.0.4' in headers['Content-Type'], 'GET /metrics failed')
    require('paper_metrics_exporter_up 1\n' in body, 'Exporter sample missing')
    require(response(port, '/metrics/not-found')[0] == 404, 'Expected 404 for child path')
    status, headers, _ = response(port, '/metrics', 'POST')
    require(status == 405 and headers['Allow'] == 'GET', 'Expected 405 and Allow: GET')
    print('PASS: /metrics HTTP 200, Prometheus format, 404, 405', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--paper-jar', type=Path, required=True, help=f'Official JAR: {PAPER_URL}')
    parser.add_argument('--accept-eula', action='store_true', required=True)
    parser.add_argument('--java', default=str(Path(os.environ['JAVA_HOME']) / 'bin/java') if 'JAVA_HOME' in os.environ else 'java')
    parser.add_argument('--mojang-jar', type=Path, help='Optional cached mojang_26.4.1.jar; Paper verifies it')
    parser.add_argument('--bluemap-jar', type=Path, help='Optional BlueMap 5.31 Paper JAR (downloads Minecraft client resources)')
    parser.add_argument('--dhsupport-jar', type=Path, help='Optional pinned DHSupport 0.16.0-SNAPSHOT JAR')
    args = parser.parse_args()
    java = shutil.which(args.java)
    require(java is not None, f'Java executable not found: {args.java}')
    java = str(Path(java).resolve())
    with args.paper_jar.open('rb') as paper:
        require(hashlib.file_digest(paper, 'sha256').hexdigest() == PAPER_SHA, 'Expected official Paper 26.4.1-81 JAR')
    jar = ROOT / 'build/libs/paper-metrics-0.1.0.jar'
    require(jar.is_file(), f'Run ./gradlew build first: {jar} missing')

    work = Path(tempfile.mkdtemp(prefix='paper-metrics-81-'))
    require(not work.is_relative_to(ROOT), 'Test world must be outside source checkout')
    print(f'Isolated test directory: {work}', flush=True)
    (work / 'plugins/bStats').mkdir(parents=True)
    (work / 'plugins/bStats/config.yml').write_text('enabled: false\n')
    shutil.copyfile(jar, work / 'plugins/PaperMetrics.jar')
    if args.mojang_jar:
        (work / 'cache').mkdir()
        shutil.copyfile(args.mojang_jar, work / 'cache/mojang_26.4.1.jar')
    minecraft, metrics = free_port(), free_port()
    while minecraft == metrics:
        metrics = free_port()
    (work / 'eula.txt').write_text('eula=true\n')
    from check_players import setup_players, check_players, check_online
    from check_integrations import setup_integrations, check_integrations
    from lab_client import ID, NAME
    setup_players(work)
    setup_integrations(work, args.bluemap_jar, args.dhsupport_jar)
    (work / 'whitelist.json').write_text(json.dumps([{'uuid': str(ID), 'name': NAME}]))
    (work / 'server.properties').write_text(
        f'server-ip=127.0.0.1\nserver-port={minecraft}\nlevel-name=smoke-world\nlevel-seed=42\n'
        'view-distance=3\nsimulation-distance=3\nonline-mode=false\nenable-query=false\n'
        'network-compression-threshold=-1\n'
        'white-list=true\nenforce-whitelist=true\n'
        'enable-rcon=false\nallow-nether=false\nlevel-type=minecraft:flat\npause-when-empty-seconds=-1\n'
        'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}\n'
    )
    log_path = work / 'console.log'
    # GNU timeout is an independent supervisor, even if Python is killed.
    launch = ['timeout', '--kill-after=10s', '150s', java, '-Xms512m', '-Xmx1g',
              '-XX:ActiveProcessorCount=4', '-Dpaper.disablePluginRemapping=true',
              '-Dpaper.disable-spark=true', f'-Dpaper.metrics.port={metrics}',
              '-Dpaper.metrics.players.details=minecraft:stone',
              f'-Dpaper.metrics.dhsupport.enabled={str(args.dhsupport_jar is not None).lower()}', '-jar',
              str(args.paper_jar.resolve()), '--nogui', '--nojline']
    with log_path.open('w') as log, subprocess.Popen(
        launch, cwd=work, stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.PIPE,
        text=True, start_new_session=True,
    ) as process:
        def command(line):
            process.stdin.write(line + '\n')
            process.stdin.flush()

        try:
            wait_for(lambda: 'Done (' in log_path.read_text(errors='replace'), seconds=110, process=process)
            log_contents = log_path.read_text(errors='replace')
            require('26.4.1-81-' in log_contents, 'Wrong Paper build in start log')
            require('[PaperMetrics] Enabling PaperMetrics' in log_contents, 'Plugin was not enabled')
            checks(metrics, command)
            from check_core import check_core
            check_core(metrics, command)
            check_integrations(metrics, command, args.bluemap_jar, args.dhsupport_jar)
            check_players(metrics, work)
            check_online(metrics, minecraft)
            (work / 'metrics.prom').write_text(response(metrics, '/metrics')[2], encoding='utf-8')
        finally:
            if process.poll() is None:
                try:
                    command('stop')
                except BrokenPipeError:
                    pass
            process.wait(timeout=165)
        require(process.returncode == 0, f'Paper stop returned {process.returncode}')
    require('[PaperMetrics] Disabling PaperMetrics' in log_path.read_text(errors='replace'), 'Plugin shutdown not logged')
    for port in (minecraft, metrics):
        with socket.socket() as sock:
            sock.settimeout(1)
            require(sock.connect_ex(('127.0.0.1', port)) != 0, f'Listener still open on {port}')
    print('PASS: Paper 26.4.1-81 shutdown and both ports closed', flush=True)


def interrupt(signum, frame):
    raise KeyboardInterrupt


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGHUP, interrupt)
    try:
        main()
    except KeyboardInterrupt:
        raise SystemExit(130) from None
