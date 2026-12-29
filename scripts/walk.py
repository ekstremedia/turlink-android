#!/usr/bin/env python3
"""A walk through the app on the emulator: a picture of each of the main screens, and what the eye may miss on it.

    /usr/bin/python3 -I scripts/walk.py                        # map, route, signed in and changelog, in every size
    /usr/bin/python3 -I scripts/walk.py --part stats           # with a synthetic calendar from e2e-stats.sh
    /usr/bin/python3 -I scripts/walk.py --size phone,letters --part map,route
    /usr/bin/python3 -I scripts/walk.py --measure .emu/walk    # only read what an earlier walk took

It is step 1, 3 and 4 of "The way of working" in the web project’s docs/design.md. The pictures and a list of where everything stood
go to .emu/walk/<screen>-<size>.png and .json (never committed: a signed-in app can show a real place). What it finds is printed,
a line each, by the numbers of the rules there:

    OVER   words lie over each other (rule 3)         CUT    a word runs into the edge of the screen (rule 4)
    TIGHT  words stand against each other (rule 5)     EDGE   words stand against their button's border (rule 5)
    LINE   words under each other nearly meet at the left (rule 2)  SMALL  a target is lower or narrower than 44 dp

The first two are faults. The others are places to look at in the picture: the phone tells only the part of a word that can be seen, so
one that something lies over at its end is TIGHT with 0 dp. The part "in" needs somebody signed in, on the local server. A screen that was
not reached is a MISS, with a picture of where the walk stood instead.

Not on the way, and to be looked at by hand when they are changed: the sign-in and account forms, the share sheet, a trip somebody shared,
the trimmer, the hidden zones, a warning, and the questions about a trip.

The walk puts the emulator's letters, theme and turning back when it is done, and the density of the device itself.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = 'no.turlink.app'
HERE = os.path.dirname(os.path.abspath(__file__))
SERIAL = os.environ.get('EMU_SERIAL', 'emulator-5554')
# What the emulator is set to for each size: density (dots an inch), letters, dark, turned on its side.
SIZES = {
    'phone': {},
    'small': {'density': 480},
    'dark': {'dark': True},
    'letters': {'letters': 1.5},
    'side': {'side': True},
}
DENSITY = 420


# --- What the eye may miss -----------------------------------------------------------------------------------------------------


def faults(nodes, density):
    """The faults of one screen, from where everything stood. `nodes` are dicts: id, text, says, press, field, box [left, top, right, bottom]."""
    dp = density / 160
    frame = [node['box'] for node in nodes if not node['text']] or [node['box'] for node in nodes]
    width = max((box[2] for box in frame), default=0)
    height = max((box[3] for box in frame), default=0)
    bar = 30 * dp  # The phone's own bar at the top is not ours.
    words = [
        node
        for node in nodes
        if node['text'].strip() and node['box'][2] > node['box'][0] and node['box'][1] > bar and node['id'] != 'clock'
    ]
    buttons = [node for node in nodes if node['press'] and node['box'][2] - node['box'][0] < width * 0.98]
    found = []
    say = lambda value: round(value / dp, 1)
    name = lambda node: '"' + node['text'].strip()[:28] + '"'

    for index, one in enumerate(words):
        left, top, right, bottom = one['box']
        for other in words[index + 1 :]:
            box = other['box']
            # A field's own box has its label in it.
            if one.get('field') or other.get('field'):
                continue
            wide = min(right, box[2]) - max(left, box[0])
            high = min(bottom, box[3]) - max(top, box[1])
            if wide > 2 * dp and high > 3 * dp:
                found.append(f'OVER   {name(one)} and {name(other)}, {say(wide)} x {say(high)} dp')
            elif high > 6 * dp and -4 * dp < wide <= 2 * dp and bottom - top < 40 * dp:
                found.append(f'TIGHT  {name(one)} and {name(other)}, {say(-wide)} dp apart')
        # What is outside the screen is not told: a word that is cut ends at the very edge.
        if left <= 0 or right >= width:
            found.append(f'CUT    {name(one)} reaches from {say(left)} to {say(right)} of {say(width)} dp')
        for button in buttons:
            box = button['box']
            inside = box[0] <= left and box[2] >= right and box[1] <= top and box[3] >= bottom
            if inside and 60 * dp < box[2] - box[0] < width * 0.8:
                room = min(left - box[0], box[2] - right)
                # Words that are the whole of their button have no border to be near.
                if dp / 2 < room < 8 * dp:
                    found.append(f'EDGE   {name(one)} has {say(room)} dp to the border of {button["id"] or button["says"][:20]}')
    # Words close under each other are read as one block: their left edges are the same, or clearly not.
    # The map's scale is on the map, and no line of a pane's.
    scale = [node['box'] for node in nodes if node['id'] == 'map-scale']
    at_left = [
        node
        for node in words
        if node['box'][0] < 60 * dp and not any(box[0] <= node['box'][0] and box[1] <= node['box'][1] and box[3] >= node['box'][3] for box in scale)
    ]
    block = sorted(at_left, key=lambda node: node['box'][1])
    for index, one in enumerate(block):
        for other in block[index + 1 :]:
            under = other['box'][1] - one['box'][3]
            aside = abs(other['box'][0] - one['box'][0]) / dp
            if -2 * dp <= under < 32 * dp and 1 < aside < 11:
                found.append(f'LINE   {name(one)} at {say(one["box"][0])} and {name(other)} at {say(other["box"][0])} dp')
    for button in buttons:
        left, top, right, bottom = button['box']
        low = min(right - left, bottom - top) / dp
        if 4 < low < 43 and top > 80 * dp and bottom < height - 60 * dp:
            found.append(f'SMALL  {button["id"] or button["says"][:20]} is {say(right - left)} x {say(bottom - top)} dp')
    return list(dict.fromkeys(found))


# --- The hand on the emulator --------------------------------------------------------------------------------------------------


def adb(*words, raw=False):
    done = subprocess.run(['adb', '-s', SERIAL, *words], capture_output=True, text=not raw, timeout=60)
    return done.stdout


def shell(*words):
    return adb('shell', *words)


def box_of(node):
    return [int(value) for value in re.findall(r'-?\d+', node.get('bounds') or '0 0 0 0')]


def tag_of(node):
    return (node.get('resource-id') or '').split('/')[-1]


def screen():
    """Everything on the screen now. A screen that moves gives no answer, so it is asked a few times."""
    for _ in range(4):
        # Or the screen before it would be read once more, where this one gives no answer.
        shell('rm', '-f', '/sdcard/walk.xml')
        shell('uiautomator', 'dump', '/sdcard/walk.xml')
        try:
            return list(ET.fromstring(adb('exec-out', 'cat', '/sdcard/walk.xml')).iter('node'))
        except ET.ParseError:
            time.sleep(0.6)
    return []


def find(want):
    """The box of `want`: a test tag, the beginning of one ("route-row-*"), or words ("=Skip")."""
    for node in screen():
        tag = tag_of(node)
        words = node.get('text') or ''
        if want.startswith('='):
            hit = words == want[1:]
        elif want.endswith('*'):
            hit = tag.startswith(want[:-1])
        else:
            hit = tag == want
        box = box_of(node)
        if hit and box[2] > box[0] and box[3] > box[1]:
            return box
    return None


class Walk:
    def __init__(self, out, size):
        self.out, self.size, self.missed = out, size, 0

    def path(self, name):
        return os.path.join(self.out, f'{name}-{self.size}')

    def picture(self, path):
        with open(path + '.png', 'wb') as file:
            file.write(adb('exec-out', 'screencap', '-p', raw=True))

    def miss(self, name, why):
        self.missed += 1
        self.picture(self.path('miss-' + name))
        print(f'{name}-{self.size}: MISS   {why}', flush=True)

    def tap(self, want, tries=3):
        for _ in range(tries):
            box = find(want)
            if box:
                x, y = str((box[0] + box[2]) // 2), str((box[1] + box[3]) // 2)
                shell('input', 'swipe', x, y, x, y, '60')
                time.sleep(1.1)
                return
            time.sleep(0.8)
        raise LookupError(want)

    def do(self, act):
        if act == '<':
            shell('input', 'keyevent', 'BACK')
            time.sleep(0.9)
        elif act in ('^', 'v'):
            # On its side a pane is a column at the left.
            wide, high = (int(value) for value in re.findall(r'(\d+)x(\d+)', shell('wm', 'size'))[-1])
            if 'side' in SIZES[self.size]:
                wide, high = high // 2, wide
            ends = (high * 7 // 10, high * 4 // 10) if act == 'v' else (high * 4 // 10, high * 7 // 10)
            shell('input', 'swipe', str(wide // 2), str(ends[0]), str(wide // 2), str(ends[1]), '260')
            time.sleep(0.8)
        elif act.startswith('?'):
            # Only where it is there.
            try:
                self.tap(act[1:], tries=1)
            except LookupError:
                pass
        else:
            self.tap(act)

    def look(self, name, *acts, wait=0.8):
        """Does what is asked, and keeps the picture and the places of what is on the screen then."""
        try:
            for act in acts:
                self.do(act)
        except (LookupError, subprocess.TimeoutExpired) as gone:
            self.miss(name, f'{gone} is not there')
            return
        time.sleep(wait)
        self.picture(self.path(name))
        nodes = [
            {
                'id': tag_of(node),
                'text': node.get('text') or '',
                'says': node.get('content-desc') or '',
                'press': node.get('clickable') == 'true',
                'field': (node.get('class') or '').endswith('EditText'),
                'box': box_of(node),
            }
            for node in screen()
        ]
        if not nodes:
            self.miss(name, 'the phone does not say what is on the screen')
            return
        density = SIZES[self.size].get('density', DENSITY)
        with open(self.path(name) + '.json', 'w', encoding='utf-8') as file:
            json.dump({'density': density, 'nodes': nodes}, file)
        for fault in faults(nodes, density):
            print(f'{name}-{self.size}: {fault}', flush=True)

    def away(self, *acts):
        """Puts away what a look opened. What is not there is no fault."""
        for act in acts:
            try:
                self.do(act)
            except (LookupError, subprocess.TimeoutExpired):
                pass

    def start(self):
        shell('am', 'force-stop', APP)
        shell('am', 'start', '-n', f'{APP}/.MainActivity')
        time.sleep(6)

    # --- The parts of the walk ---

    def changelog(self):
        self.start()
        self.look('settings', 'map-menu', 'map-menu-settings')
        for _ in range(8):
            if find('map-changelog-open'):
                break
            self.away('v')
        self.look('changelog', 'map-changelog-open', wait=2)
        self.away('<')

    def map(self):
        self.start()
        self.look('map', wait=2)
        self.look('layers', 'map-layers')
        self.away('<')
        self.look('menu', 'map-menu')
        self.away('<')
        self.look('weather', 'map-weather', wait=1.5)
        self.look('weather-end', 'v')
        self.away('map-weather-close')
        self.look('settings', 'map-menu', 'map-menu-settings')
        self.look('settings-end', 'v', 'v')
        self.start()
        # The radar can come back open or hidden. A phone's layers panel closes when it turns the layer on.
        if not find('map-radar'):
            if find('map-radar-toggle'):
                self.away('map-radar-toggle')
            else:
                self.away('map-layers', 'map-layer-radar')
                if find('map-layers-menu'):
                    self.away('<')
        if find('map-radar'):
            self.look('radar', wait=3)
            self.look('radar-hidden', 'map-radar-hide')
            self.look('radar-restored', 'map-radar-toggle')
            self.look('credits', 'map-credits-button')
            self.away('map-credits-ok', 'map-radar-off')
        else:
            self.miss('radar', 'the site did not offer a radar strip')
            self.look('credits', 'map-credits-button')
            self.away('map-credits-ok')

    def route(self):
        self.start()
        self.look('finder', 'map-find', wait=3)
        self.look('finder-mine', 'route-tab-mine')
        self.away('route-tab-public')
        # On its side the map shows less ground, and there may be no route on it.
        self.look('route', '?route-widen', 'route-row-*', wait=3)
        self.look('route-end', 'v')
        self.away('^')
        self.look('following', 'route-follow', wait=2.5)
        self.look('following-sheet', 'map-pair-route')
        self.away('map-pair-route')
        self.look('before-recording', 'map-record', wait=2)
        self.away('map-zone-offer-skip')
        track = os.path.join(HERE, 'routes', 'walk-jotunheimen-synthetic.txt')
        move = ['bash', os.path.join(HERE, 'emu.sh'), '-s', SERIAL, 'route', track, '--speed', '100', '--every', '1']
        moved = subprocess.run(move, capture_output=True, text=True, timeout=600)
        if moved.returncode:
            self.miss('walking', 'nobody walked: ' + (moved.stderr.strip().splitlines() or ['no word of why'])[-1])
        self.look('walk-sheet', 'map-pair-walk')
        self.look('finish', 'map-finish', wait=1.2)
        self.look('discard', 'map-finish-discard')
        self.away('map-discard-confirm', 'map-pair-route', 'map-follow-stop')

    def statistics(self):
        """Signed in with synthetic history from scripts/e2e-stats.sh. No profile or recording is changed."""
        self.start()
        self.look('stats-menu', 'map-menu')
        try:
            self.tap('map-menu-stats')
            if not any(find('stats-ridge') for _ in range(4)):
                self.miss('stats', 'no walking calendar')
                return
        except (LookupError, subprocess.TimeoutExpired) as gone:
            self.miss('stats', str(gone))
            return
        self.look('stats-month')
        self.look('stats-day', 'stats-day', wait=1.2)
        self.look('stats-year', 'stats-year')
        self.look('stats-all', 'stats-all')
        self.look('stats-records', 'v', 'v', 'v')
        self.start()
        self.look('stats-profile', 'map-menu', 'map-menu-profile')
        self.look('stats-measurements', 'v', 'v')

    def signed(self):
        self.start()
        self.look('mine', 'map-find', 'route-tab-mine', wait=2)
        # Near the place the map shows there may be none of one's own: the list of them all has one.
        self.look('mine-all', 'map-finder-to-mine', wait=1.5)
        self.look('review', 'map-trip-*', wait=3)
        self.look('review-menu', 'map-trip-menu-*')
        self.start()
        self.look('profile', 'map-menu', 'map-menu-profile', wait=2.5)
        self.look('profile-end', 'v', 'v')
        self.start()
        self.look('friends', 'map-friends', wait=2.5)


def put(size):
    """Sets the emulator to a size."""
    shell('wm', 'density', str(size['density']) if 'density' in size else 'reset')
    shell('settings', 'put', 'system', 'font_scale', str(size.get('letters', 1.0)))
    shell('cmd', 'uimode', 'night', 'yes' if size.get('dark') else 'no')
    shell('cmd', 'window', 'user-rotation', 'lock', '1' if size.get('side') else '0')
    time.sleep(2)


def measure(folder):
    count = 0
    for file in sorted(os.listdir(folder)):
        if not file.endswith('.json'):
            continue
        with open(os.path.join(folder, file), encoding='utf-8') as kept:
            stood = json.load(kept)
        for fault in faults(stood['nodes'], stood['density']):
            print(f'{file[:-5]}: {fault}')
            count += fault.startswith(('OVER', 'CUT'))
    return count


def main():
    parts = {'map': Walk.map, 'route': Walk.route, 'in': Walk.signed, 'stats': Walk.statistics, 'changelog': Walk.changelog}
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument('--size', default=','.join(SIZES), help='of ' + ', '.join(SIZES))
    ask.add_argument('--part', default='map,route,in,changelog', help='of ' + ', '.join(parts))
    ask.add_argument('--out', default=os.path.join(HERE, '..', '.emu', 'walk'))
    ask.add_argument('--measure', metavar='FOLDER', help='read an earlier walk, and touch no emulator')
    said = ask.parse_args()
    if said.measure:
        sys.exit(1 if measure(said.measure) else 0)
    sizes, chosen = said.size.split(','), said.part.split(',')
    unknown = [word for word in sizes if word not in SIZES] + [word for word in chosen if word not in parts]
    if unknown:
        ask.error('no such size or part: ' + ', '.join(unknown))
    os.makedirs(said.out, exist_ok=True)
    missed = 0
    letters = shell('settings', 'get', 'system', 'font_scale').strip()
    turning = re.match(r'free|lock \d', shell('cmd', 'window', 'user-rotation'))
    before = {
        'letters': letters if re.fullmatch(r'[\d.]+', letters) else 1.0,
        'dark': 'yes' in shell('cmd', 'uimode', 'night'),
    }
    try:
        for size in sizes:
            put(SIZES[size])
            walk = Walk(said.out, size)
            for part in chosen:
                parts[part](walk)
            missed += walk.missed
    finally:
        put(before)
        if turning:
            shell('cmd', 'window', 'user-rotation', *turning[0].split())
    print(f'pictures in {os.path.normpath(said.out)}, {missed} not reached')


if __name__ == '__main__':
    main()
