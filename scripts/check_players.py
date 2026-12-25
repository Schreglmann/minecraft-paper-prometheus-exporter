"""Deterministic offline fixtures; the plugin reads only the lab world's files."""
import gzip
import json
from pathlib import Path
import struct
import check_core
import smoke

UUID = '8d4a2274-2e5a-45e3-bf81-dea84d986581'


def stat_file(work):
    return work / f'smoke-world/players/stats/{UUID}.json'


def setup_players(work):
    stats = stat_file(work)
    stats.parent.mkdir(parents=True, exist_ok=True)
    stats.write_text(json.dumps({'stats': {
        'minecraft:custom': {'minecraft:play_time': 54000, 'minecraft:walk_one_cm': 12345,
                             'minecraft:time_since_death': 250, 'minecraft:damage_dealt': 39},
        'minecraft:mined': {'minecraft:stone': 6, 'minecraft:granite': 4},
    }}))
    advancements = work / f'smoke-world/players/advancements/{UUID}.json'
    advancements.parent.mkdir(parents=True, exist_ok=True)
    advancements.write_text(json.dumps({'minecraft:story/mine_stone': {'done': True},
                                        'minecraft:story/smelt_iron': {'done': False},
                                        'minecraft:recipes/misc/stone': {'done': True},
                                        'DataVersion': 0}))
    data = work / f'smoke-world/players/data/{UUID}.dat'
    data.parent.mkdir(parents=True, exist_ok=True)

    def tag(kind, key, payload):
        name = key.encode('ascii')
        return bytes([kind]) + struct.pack('>H', len(name)) + name + payload

    data.write_bytes(gzip.compress(b'\x0a\x00\x00' + b''.join([
        tag(3, 'XpTotal', struct.pack('>i', 120)),
        tag(3, 'XpLevel', struct.pack('>i', 8)),
        tag(3, 'Score', struct.pack('>i', 170)),
        tag(3, 'foodLevel', struct.pack('>i', 15)),
        tag(5, 'Health', struct.pack('>f', 18.5)),
        tag(10, 'bukkit', tag(8, 'lastKnownName', b'\x00\x0dSavedOnlyTest') + b'\x00'),
    ]) + b'\x00'))


def check_online(metrics, minecraft):
    from lab_client import join, ID
    label = '{player_uuid="' + str(ID) + '"}'
    with join(minecraft):
        def seen():
            text = check_core.samples(metrics)
            if f'paper_player_online{label} 1\n' in text:
                return text
            return None

        text = smoke.wait_for(seen, seconds=17)
        smoke.require(check_core.number(text, f'paper_player_ping_seconds{label}') >= 0, 'Live ping missing')
        smoke.require(check_core.number(text, f'paper_player_health_points{label}') > 0, 'Live health missing')
        smoke.require(check_core.number(text, f'paper_player_last_join_timestamp_seconds{label}') > 0, 'Join missing')

    def quit_seen():
        text = check_core.samples(metrics)
        if f'paper_player_online{label} 0\n' in text:
            return text
        return None

    text = smoke.wait_for(quit_seen, seconds=17)
    smoke.require(check_core.number(text, f'paper_player_last_session_seconds{label}') >= 0, 'Session length missing')
    smoke.require(f'paper_player_ping_seconds{label}' not in text, 'Disconnected player still has a live ping')
    # This file was produced by real Paper on quit, not by setup_players().
    def save_seen():
        text = check_core.samples(metrics)
        if f'paper_player_saved_xp_total{label} ' in text:
            return text
        return None

    saved = smoke.wait_for(save_seen, seconds=17)
    smoke.require(check_core.number(saved, f'paper_player_play_time_ticks_total{label}') > 0, 'Saved play time missing')
    print('PASS: real loopback login, live health/ping, quit and session duration', flush=True)


def check_players(port, work):
    def seen():
        text = check_core.samples(port)
        return text if f'player_uuid="{UUID}"' in text else None

    text = smoke.wait_for(seen, seconds=17)

    def equal(metric, value, suffix='', text=text):
        sample = f'paper_player_{metric}{{player_uuid="{UUID}"{suffix}}}'
        smoke.require(check_core.number(text, sample) == value, f'Unexpected value for {sample}')

    equal('online', 0)
    equal('play_time_ticks_total', 54000)
    equal('movement_meters_total', 123.45, ',mode="walk"')
    equal('time_since_death_ticks', 250)
    equal('damage_health_points_total', 3.9, ',kind="dealt"')
    equal('actions_total', 10, ',action="mined"')
    equal('actions_by_type_total', 6, ',action="mined",type="minecraft:stone"')
    smoke.require('type="minecraft:granite"' not in text, 'Unlisted type published')
    equal('advancements_complete', 2)
    equal('advancements_without_recipes', 1)
    equal('saved_xp_total', 120)
    equal('saved_xp_level', 8)
    equal('saved_score', 170)
    equal('saved_health_points', 18.5)
    equal('info', 1, ',name="SavedOnlyTest"')
    smoke.require(f'paper_player_ping_seconds{{player_uuid="{UUID}"}}' not in text, 'Offline live ping exported')

    # A truncated write must not overwrite the last good stats with zeroes or incomplete totals.
    stat_file(work).write_text('{"stats":')
    smoke.wait_for(lambda: 'paper_player_file_errors 1\n' in check_core.samples(port), seconds=20)
    text = check_core.samples(port)
    equal('play_time_ticks_total', 54000, text=text)

    stats_dir = stat_file(work).parent
    moved_stats = stats_dir.with_name('stats-moved')
    stat_file(work).write_text(json.dumps({'stats': {
        'minecraft:custom': {'minecraft:play_time': 54000},
    }}))
    smoke.wait_for(lambda: 'paper_player_file_errors 0\n' in check_core.samples(port), seconds=20)
    stats_dir.rename(moved_stats)
    try:
        stats_dir.write_text('not a directory')
        smoke.wait_for(lambda: 'paper_player_file_errors 1\n' in check_core.samples(port), seconds=20)
        text = check_core.samples(port)
        equal('play_time_ticks_total', 54000, text=text)
    finally:
        stats_dir.unlink(missing_ok=True)
        moved_stats.rename(stats_dir)
    smoke.wait_for(lambda: 'paper_player_file_errors 0\n' in check_core.samples(port), seconds=20)

    stats = stat_file(work)
    displaced = stats.with_name(stats.name + '.regular')
    stats.rename(displaced)
    try:
        stats.symlink_to(displaced.name)
        smoke.wait_for(lambda: 'paper_player_file_errors 1\n' in check_core.samples(port), seconds=20)
        text = check_core.samples(port)
        equal('play_time_ticks_total', 54000, text=text)
    finally:
        stats.unlink(missing_ok=True)
        displaced.rename(stats)
    print('PASS: offline totals from cache, invalid JSON and non-regular player paths preserve last good sample', flush=True)
