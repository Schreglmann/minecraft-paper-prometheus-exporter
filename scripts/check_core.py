"""Core integration assertions: exercise Paper's real chunk lifecycle."""
import re
import smoke


def samples(port):
    status, _, text = smoke.response(port, '/metrics')
    smoke.require(status == 200, 'Scrape failed')
    return text


def number(text, sample):
    match = re.search(r'^' + re.escape(sample) + r' (\S+)$', text, re.MULTILINE)
    smoke.require(match is not None, f'Missing {sample}')
    return float(match[1])


def check_core(port, command):
    def world(metric):
        return number(samples(port), f'paper_world_chunks_{metric}{{world="minecraft:overworld"}}')

    def first_snapshot():
        text = samples(port)
        return text if 'paper_server_tps{' in text else None

    text = first_snapshot() or smoke.wait_for(first_snapshot, seconds=8)
    smoke.require(number(text, 'paper_server_tps{window="1m"}') > 0, 'TPS must be positive')
    smoke.require(number(text, 'paper_server_mspt') >= 0, 'MSPT must be nonnegative')
    smoke.require(number(text, 'paper_jvm_memory_used_bytes{area="heap"}') > 0, 'Heap usage must be positive')
    smoke.require(number(text, 'paper_process_cpu_seconds_total') > 0, 'Paper CPU time must be positive')
    generated = world('generated_total')
    command('forceload add 16000 16000')
    smoke.wait_for(lambda: world('generated_total') > generated)
    command('save-all flush')
    unloaded = world('unloaded_total')
    command('forceload remove 16000 16000')
    smoke.wait_for(lambda: world('unloaded_total') > unloaded, seconds=30)
    generated = world('generated_total')
    loaded = world('load_events_total')
    command('forceload add 16000 16000')
    smoke.wait_for(lambda: world('load_events_total') > loaded)
    smoke.require(world('generated_total') == generated, 'Reloading a saved chunk increased new-chunk counter')
    print('PASS: Paper/JVM values, new chunks counted, saved chunk reload not counted as new', flush=True)
