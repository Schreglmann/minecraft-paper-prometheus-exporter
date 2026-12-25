"""Optional integration smoke fixtures. Only installs exact lab JARs in a new lab world."""
import hashlib
from pathlib import Path
import shutil
import zipfile
import check_core
import smoke

BLUE_SHA = '161b6001aa746a047bc42f4938c7f54d55bec43f380114002a6ce46522e8cc9a'
DH_SHA = '06d3c426b8707d2f40cb217acb484f5f3e1ce8aea2f5e261f8c2759daeb1ec87'


def install(work, source, name, sha):
    with source.open('rb') as jar:
        smoke.require(hashlib.file_digest(jar, 'sha256').hexdigest() == sha, f'Unexpected {name} artifact')
    dest = work / 'plugins' / (name + '.jar')
    shutil.copyfile(source, dest)
    folder = work / 'plugins' / name
    folder.mkdir()
    return folder, dest


def setup_integrations(work, blue: Path | None, dh: Path | None):
    if blue is not None:
        folder, _ = install(work, blue, 'BlueMap', BLUE_SHA)
        (folder / 'core.conf').write_text('''accept-download: true
render-thread-count: 1
scan-for-mod-resources: false
metrics: false
''')
        (folder / 'webserver.conf').write_text('enabled: false\n')
        (folder / 'webapp.conf').write_text('enabled: false\n')
        (folder / 'plugin.conf').write_text('live-player-markers: false\nskin-download: false\n')
    if dh is not None:
        folder, jar = install(work, dh, 'DHSupport', DH_SHA)
        with zipfile.ZipFile(jar) as archive:
            config = archive.read('config.yml').decode('utf-8')
        config = config.replace('#check_for_updates: false', 'check_for_updates: false')
        (folder / 'config.yml').write_text(config)


def check_integrations(port, command, blue, dh):
    def available(name):
        return f'paper_metrics_integration_available{{integration="{name}"}}'

    def until(sample, value, *, seconds=25):
        return smoke.wait_for(lambda: f'{sample} {value}\n' in check_core.samples(port), seconds=seconds)

    until(available('bluemap'), int(blue is not None), seconds=45)
    until(available('dhsupport'), int(dh is not None))
    text = check_core.samples(port)
    if blue is None:
        smoke.require('paper_bluemap_render_queue' not in text, 'A missing BlueMap must not report a queue')
    else:
        smoke.require(check_core.number(text, 'paper_bluemap_render_threads') >= 1, 'Expected a BlueMap worker')
        smoke.require(check_core.number(text, 'paper_bluemap_maps_loaded') >= 1, 'Expected at least one lab map')
        smoke.require(check_core.number(text, 'paper_bluemap_render_queue') >= 0, 'Invalid BlueMap queue size')
        until('paper_bluemap_renderer_running', 1)
        command('bluemap stop')
        until('paper_bluemap_renderer_running', 0)
        command('bluemap start')
        until('paper_bluemap_renderer_running', 1)
        print('PASS: BlueMap 5.31 API, real renderer stop/start, queue, threads, maps', flush=True)
    if dh is None:
        smoke.require('paper_dhsupport_clients' not in text, 'A missing DHSupport must not report clients')
    else:
        until('paper_dhsupport_clients', 0)
        world = '{world="minecraft:overworld"}'
        until('paper_dhsupport_pregen_running' + world, 0)
        command('dhs pregen start smoke-world 0 0 8')
        def target():
            snapshot = check_core.samples(port)
            if 'paper_dhsupport_pregen_lods_planned' + world in snapshot:
                return snapshot
            return None
        snapshot = smoke.wait_for(target, seconds=25)
        smoke.require(check_core.number(snapshot, 'paper_dhsupport_pregen_lods_planned' + world) > 0,
                      'DHSupport plan had no LODs')
        reported = 'paper_dhsupport_pregen_lods_reported' + world

        def progress():
            snapshot = check_core.samples(port)
            if reported in snapshot and check_core.number(snapshot, reported) > 0:
                return snapshot
            return None

        snapshot = smoke.wait_for(progress, seconds=25)
        plan = check_core.number(snapshot, 'paper_dhsupport_pregen_lods_planned' + world)
        completed = check_core.number(snapshot, reported)
        valid = check_core.number(snapshot, 'paper_dhsupport_pregen_progress_valid' + world)
        smoke.require(valid == (0 <= completed <= plan), 'Invalid DHSupport progress classification')
        ratio = 'paper_dhsupport_pregen_progress_ratio' + world
        if valid:
            smoke.require(check_core.number(snapshot, ratio) == completed / plan, 'Invalid DHSupport progress ratio')
        else:
            rate = 'paper_dhsupport_pregen_reported_lods_per_second' + world
            smoke.require(ratio not in snapshot and rate not in snapshot,
                          'Inconsistent upstream reading must not publish a ratio or rate')
        print(f'PASS: DHSupport 0.16.0-SNAPSHOT, clients gauge, real pregen reported={completed:g}, planned={plan:g}, valid={valid:g}', flush=True)
    if blue is None and dh is None:
        print('PASS: absent optional plugins are unavailable, not zero queues/clients', flush=True)
