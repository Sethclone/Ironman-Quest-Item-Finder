#!/usr/bin/env python3
"""Build src/main/resources/com/itemfinder/data.json from the OSRS Wiki Bucket API.

    python -I scripts/build_data.py            # uses .cache/ for already-fetched queries
    python -I scripts/build_data.py --refresh  # re-download everything

Wiki content: https://oldschool.runescape.wiki, licensed CC BY-NC-SA 3.0.
Unresolved quest item text is printed to stderr; fix those quests in scripts/overrides.json.
"""
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
CACHE = ROOT / '.cache'
OUT = ROOT / 'src/main/resources/com/itemfinder/data.json'
TMP = CACHE / 'data.json.tmp'  # checked by self_check() before it replaces OUT
OVERRIDES = ROOT / 'scripts/overrides.json'
API = 'https://oldschool.runescape.wiki/api.php'
UA = 'runelite-item-finder-databuild/0.1'
PAGE = 5000
MAX_POINTS = 20      # locations per source; SP picks the cheapest of them
MAX_DROPS = 5        # best-rate monsters kept per item
LOW_COMBAT = 100     # ...plus the best-rate monsters up to this level
QUEST_HELPER_REPO = 'https://github.com/Zoinkwiz/quest-helper.git'
RUNELITE_API = 'https://raw.githubusercontent.com/runelite/runelite/master/runelite-api/src/main/java/net/runelite/api/'
RECIPE_DEPTH = 3

# Facilities the wiki has no coordinates for. ponytail: hand-picked F2P spots, add more when routes miss them.
FACILITY_FALLBACK = {
    'furnace': [[3226, 3254, 0], [3275, 3186, 0], [2974, 3369, 0], [3109, 3499, 0]],
    'anvil': [[3188, 3426, 0], [2950, 3451, 0]],
    'range': [[3211, 3215, 0], [3273, 3180, 0]],
    'cooking range': [[3211, 3215, 0], [3273, 3180, 0]],
    'tannery': [[3274, 3192, 0]],  # Ellis, Al Kharid
    'sbott': [[3490, 3503, 0]],  # Canifis tanner
    'sawmill': [[3302, 3491, 0]],  # Varrock sawmill operator
    'bone grinder': [[3658, 3524, 1]],  # Port Phasmatys, Ectofuntus top floor
    'ectofuntus': [[3659, 3519, 0]],
    # Too common for the wiki to list: a few spots by a bank.
    'tree': [[3165, 3455, 0], [3087, 3234, 0], [2717, 3497, 0], [3190, 3245, 0]],
    'oak tree': [[3164, 3420, 0], [3102, 3243, 0], [2722, 3483, 0], [1675, 3624, 0]],
    'achey tree': [[2347, 3063, 0]],
}
# Gathering: the recipe bucket lists a resource node (Oak tree, Iron rocks) as the facility, with no output.
GATHER_VERBS = {'Woodcutting': 'Chop', 'Mining': 'Mine', 'Fishing': 'Catch'}
# A tool the wiki names generically: any of these will do.
TOOL_GROUPS = {
    'axe': ['Bronze axe', 'Iron axe', 'Steel axe', 'Black axe', 'Mithril axe', 'Adamant axe', 'Rune axe',
            'Dragon axe', 'Crystal axe', 'Infernal axe', '3rd age axe'],
    'pickaxe': ['Bronze pickaxe', 'Iron pickaxe', 'Steel pickaxe', 'Black pickaxe', 'Mithril pickaxe',
                'Adamant pickaxe', 'Rune pickaxe', 'Dragon pickaxe', 'Crystal pickaxe', 'Infernal pickaxe',
                '3rd age pickaxe'],
}
# Rare drop table items (key halves, shield left half, ...) are farmed here with a ring of wealth, whatever
# the rate: always offered, past the rarity and combat filters.
RDT_FARM = 'Gorak'
# Monsters that are much faster to farm for some items: when they drop an item, its other drops aren't offered.
PREFERRED_DROPS = [(lambda name: name.endswith(' talisman'), {'abyssal leech', 'abyssal guardian', 'abyssal walker'}, 'in the Abyss')]
# Facilities whose spots are other wiki pages' locations (facility -> pages).
FACILITY_PAGES = {'water': ['Well', 'Fountain', 'Sink'], 'teak': ['Teak tree'], 'mahogany': ['Mahogany tree']}
# Wiki quest pages whose title isn't RuneLite's Quest name (lower-case wiki title -> Quest constant).
QUEST_ALIASES = {
    "recipe for disaster/full guide": 'RECIPE_FOR_DISASTER',
    "recipe for disaster/another cook's quest": 'RECIPE_FOR_DISASTER__ANOTHER_COOKS_QUEST',
    "recipe for disaster/freeing the mountain dwarf": 'RECIPE_FOR_DISASTER__MOUNTAIN_DWARF',
    "recipe for disaster/freeing the goblin generals": 'RECIPE_FOR_DISASTER__WARTFACE__BENTNOZE',
    "recipe for disaster/freeing pirate pete": 'RECIPE_FOR_DISASTER__PIRATE_PETE',
    "recipe for disaster/freeing the lumbridge guide": 'RECIPE_FOR_DISASTER__LUMBRIDGE_GUIDE',
    "recipe for disaster/freeing evil dave": 'RECIPE_FOR_DISASTER__EVIL_DAVE',
    "recipe for disaster/freeing skrach uglogwee": 'RECIPE_FOR_DISASTER__SKRACH_UGLOGWEE',
    "recipe for disaster/freeing sir amik varze": 'RECIPE_FOR_DISASTER__SIR_AMIK_VARZE',
    "recipe for disaster/freeing king awowogei": 'RECIPE_FOR_DISASTER__KING_AWOWOGEI',
    "recipe for disaster/defeating the culinaromancer": 'RECIPE_FOR_DISASTER__CULINAROMANCER',
}
FUZZY_RATES = {'common': 1 / 8, 'uncommon': 1 / 32, 'rare': 1 / 128, 'very rare': 1 / 512}


def lua(s):
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'


def get(params):
    url = API + '?' + urllib.parse.urlencode(dict(params, format='json'))
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': UA}), timeout=90) as r:
                data = json.load(r)
            time.sleep(0.3)
            return data
        except OSError:
            if attempt == 3:
                raise
            time.sleep(5 * (attempt + 1))


def cached(name, fetch):
    path = CACHE / (hashlib.sha1(name.encode()).hexdigest() + '.json')
    if path.exists() and '--refresh' not in sys.argv:
        return json.loads(path.read_text('utf-8'))
    result = fetch()
    CACHE.mkdir(exist_ok=True)
    path.write_text(json.dumps(result), 'utf-8')
    return result


def bucket(table, fields, where=None):
    query = 'bucket(%s).select(%s)' % (lua(table), ','.join(map(lua, fields)))
    if where:
        query += '.where(%s)' % where

    def fetch():
        rows = []
        while True:
            data = get({'action': 'bucket', 'query': '%s.limit(%d).offset(%d).run()' % (query, PAGE, len(rows))})
            if 'error' in data:
                raise RuntimeError('%s in %s' % (data['error'], query))
            rows += data['bucket']
            if len(data['bucket']) < PAGE:
                return rows
    return cached(query, fetch)


def redirects(titles):
    """{key(from): key(to)} for wiki redirects such as 'balls of wool' -> 'Ball of wool'."""
    out, titles = {}, sorted(set(titles))
    for i in range(0, len(titles), 50):
        part = '|'.join(titles[i:i + 50])
        data = cached('redirects:' + part, lambda: get({'action': 'query', 'redirects': 1, 'titles': part}))
        q = data.get('query', {})
        norm = {n['to']: n['from'] for n in q.get('normalized', [])}
        for r in q.get('redirects', []):
            out[key(norm.get(r['from'], r['from']))] = key(r['to'])
    return out


def bucket_in(table, fields, field, values, chunk=40):
    rows, values = [], sorted(set(values))
    for i in range(0, len(values), chunk):
        part = values[i:i + chunk]
        rows += bucket(table, fields, 'bucket.Or(%s)' % ','.join('{%s,%s}' % (lua(field), lua(v)) for v in part))
    return rows


def key(name):
    """Wiki title -> lookup key (first letter is case-insensitive, '_' == ' ', drop #anchor)."""
    return name.split('#')[0].replace('_', ' ').strip().lower()


def points(coord_strings, plane):
    """First coordinate of a wiki location row: one representative point per spawn area / NPC spot."""
    for s in coord_strings or []:
        m = re.match(r'\s*(?:x:)?(\d+)\s*,\s*(?:y:)?(\d+)', s)
        if m:
            return [[int(m[1]), int(m[2]), plane or 0]]
    return []


def feature_points(features_json):
    out = []
    for f in json.loads(features_json or '[]'):
        g, plane = f.get('geometry') or {}, (f.get('properties') or {}).get('plane', 0)
        c = g.get('coordinates')
        if g.get('type') == 'Point':
            out.append([int(c[0]), int(c[1]), plane])
        elif g.get('type') == 'Polygon' and c:
            xs, ys = [p[0] for p in c[0]], [p[1] for p in c[0]]
            out.append([(min(xs) + max(xs)) // 2, (min(ys) + max(ys)) // 2, plane])
    return out


def drop_rate(s):
    s = (s or '').replace(',', '').strip().lower()
    if s.startswith('always'):
        return 1.0
    m = re.match(r'([\d.]+)\s*/\s*([\d.]+)', s)
    if m and float(m[2]) > 0:
        return float(m[1]) / float(m[2])
    return FUZZY_RATES.get(s)


LINK = re.compile(r'\[\[([^\]|]+)(?:\|[^\]]*)?\]\]')


def clean_line(line):
    line = re.sub(r'<span[^>]*>.*?</span>', ' ', line)
    line = re.sub(r'<[^>]+>|\[\[File:[^\]]*\]\]|\{\{[^}]*\}\}', ' ', line)
    return line.replace("'''", '').replace("''", '')


def head_of(line):
    """Text before the first '(' that is not inside a [[link]]."""
    depth = 0
    for i, ch in enumerate(line):
        if line.startswith('[[', i):
            depth += 1
        elif line.startswith(']]', i):
            depth -= 1
        elif ch == '(' and depth == 0:
            return line[:i]
    return line


def parse_items(text, ids_by_key, unresolved):
    reqs = []
    for raw in (text or '').splitlines():
        if not re.match(r'\*(?!\*)', raw):
            continue  # '**' lines are notes/sub-options
        line = clean_line(raw)
        during = bool(re.search(r'obtain(?:ed|able)[^.]*during the quest', line, re.I))
        # Split "A, B and C" into items, but never inside a [[link]] such as [[Pestle and mortar]].
        for seg in re.split(r'(?:,\s+(?!\d)|\s+and\s+|\s+as well as\s+|\s+plus\s+)(?![^\[]*\]\])', head_of(line).lstrip('* ')):
            ids, names = [], []
            for target in LINK.findall(seg):
                found = ids_by_key.get(key(target))
                if found:
                    ids += [i for i in found if i not in ids]
                    names.append(target.split('#')[0].strip())
                elif not target.startswith(('File:', 'Category:')):
                    unresolved.add(target)
            # "[[Talisman]] or [[Runecraft cape]]": an alternative we can't count, so don't demand the others.
            uncountable = any(LINK.search(alt) and not any(ids_by_key.get(key(t)) for t in LINK.findall(alt))
                              for alt in re.split(r'\bor\b', seg))
            if not ids or uncountable:
                continue
            m = re.match(r'\s*([\d,]+)\s*x?\s', seg)
            qty = int(m[1].replace(',', '')) if m else 1
            name = names[0][:1].upper() + names[0][1:]
            if not any(r['ids'] == ids for r in reqs):
                reqs.append({'name': name, 'ids': ids, 'qty': qty, 'duringQuest': during})
    return reqs


def runelite_source(path):
    return cached('runelite:' + path, lambda: urllib.request.urlopen(
        urllib.request.Request(RUNELITE_API + path, headers={'User-Agent': UA}), timeout=90).read().decode('utf-8'))


def int_constants(src):
    """Top-level 'public static final int NAME = 123;' of a gameval class (nested classes are indented deeper)."""
    return {k: int(v) for k, v in re.findall(r'^\tpublic static final int (\w+) = (-?\d+);', src, re.M)}


def quest_constants():
    """RuneLite Quest enum: lower-case display name (also with " (miniquest)") -> constant name."""
    consts = {}
    for const, name in re.findall(r'^\t(\w+)\(\d+, "([^"]+)"\)', runelite_source('Quest.java'), re.M):
        consts[name.lower()] = const
        consts[name.lower() + ' (miniquest)'] = const
    return dict(consts, **QUEST_ALIASES)


def balanced(src, start):
    """src[start] is '(' or '{': return the text inside the matching bracket and the index after it."""
    open_ch, close_ch = src[start], {'(': ')', '{': '}'}[src[start]]
    depth = 0
    for i in range(start, len(src)):
        if src[i] == open_ch:
            depth += 1
        elif src[i] == close_ch:
            depth -= 1
            if depth == 0:
                return src[start + 1:i], i + 1
    return src[start + 1:], len(src)


def split_args(args):
    out, depth, cur = [], 0, ''
    for ch in args:
        depth += ch in '([{'
        depth -= ch in ')]}'
        if ch == ',' and depth == 0:
            out.append(cur.strip())
            cur = ''
        else:
            cur += ch
    return out + [cur.strip()] if cur.strip() else out


def method_body(src, name):
    m = re.search(r'\b' + name + r'\s*\(\s*\)\s*\{', src)
    return balanced(src, m.end() - 1)[0] if m else ''


def quest_helper_diaries(item_consts, varbit_consts, varp_consts):
    """Diary tiers from Quest Helper's source (BSD-2, see LICENSE-QuestHelper): items, skills, quests, completion varbit."""
    qh = CACHE / 'quest-helper'
    if not qh.exists():
        subprocess.run(['git', 'clone', '-q', '--depth', '1', QUEST_HELPER_REPO, str(qh)], check=True)
    elif '--refresh' in sys.argv:
        subprocess.run(['git', '-C', str(qh), 'pull', '-q', '--depth', '1'], check=True)
    root = qh / 'src/main/java/com/questhelper'
    enum_src = (root / 'questinfo/QuestHelperQuest.java').read_text('utf-8')
    qh_quest = dict(re.findall(r'^\t(\w+)\(new \w+\(\),\s*Quest\.(\w+)', enum_src, re.M))
    qvarbits = dict(re.findall(r'(\w+)\(VarbitID\.(\w+)\)', (root / 'questinfo/QuestVarbits.java').read_text('utf-8')))

    coll_src = (root / 'collections/ItemCollections.java').read_text('utf-8')
    collections, parts = {}, re.split(r'^\t([A-Z][A-Z0-9_]+)\(', coll_src, flags=re.M)
    for name, body in zip(parts[1::2], parts[2::2]):
        collections[name] = [item_consts[x] for x in re.findall(r'ItemID\.(\w+)', body) if x in item_consts]

    def ids_in(text):
        ids = [item_consts[x] for x in re.findall(r'ItemID\.(\w+)', text) if x in item_consts]
        for c in re.findall(r'ItemCollections\.(\w+)', text):
            ids += collections.get(c, [])
        return list(dict.fromkeys(ids))

    files = {f.stem: f for f in (root / 'helpers/achievementdiaries').rglob('*.java')}
    diaries = {}
    for const, cls, title, varbit, value in re.findall(
            r'^\t(\w+)\(new (\w+)\(\),\s*"([^"]+)",\s*QuestVarbits\.(\w+),\s*(\d+),\s*QuestDetails\.Type\.ACHIEVEMENT_DIARY',
            enum_src, re.M):
        if cls not in files:
            continue
        src = files[cls].read_text('utf-8')
        # Task-not-done flags: notOakShortbow = new VarplayerRequirement(VarPlayerID.WESTERN_ACHIEVEMENT_DIARY, false, 10)
        flags = {}
        for v, varp, bit in re.findall(r'(\w+)\s*=\s*new VarplayerRequirement\(\s*VarPlayerID\.(\w+)\s*,\s*false\s*,\s*(\d+)\s*\)', src):
            if varp in varp_consts:
                flags[v] = {'varp': varp_consts[varp], 'bit': int(bit)}
        for v, vb, val, op in re.findall(
                r'(\w+)\s*=\s*new VarbitRequirement\(\s*VarbitID\.(\w+)\s*,\s*(\d+)\s*(?:,\s*Operation\.(\w+))?\s*\)', src):
            if vb in varbit_consts and op in ('', 'EQUAL', 'LESS_EQUAL', 'NOT_EQUAL'):
                flags[v] = {'varbit': varbit_consts[vb], 'value': int(val), 'op': op or 'EQUAL'}

        def shown_when(var):
            """Task flags in var's .showConditioned(...): needed while any of those tasks is not done.
            ponytail: AND/OR inside Conditions(...) is flattened to OR, so an item can show a bit longer than QH's."""
            found = {}
            for arg in re.findall(r'(?m)^\s*' + var + r'\b\s*(?:=|\.)[^;]*?showConditioned\(([^;]*)', src):
                for sym in re.findall(r'\w+', arg):
                    if sym in flags:
                        found[json.dumps(flags[sym], sort_keys=True)] = flags[sym]
            return list(found.values())

        items = {}  # var -> {'name', 'ids', 'qty', 'tasks'}
        for m in re.finditer(r'(\w+)\s*=\s*new (?:ItemRequirement|TeleportItemRequirement)\s*\(', src):
            args, end = balanced(src, m.end() - 1)
            a = split_args(args)
            if a and a[0] == 'true':
                a = a[1:]
            if len(a) < 2 or not a[0].startswith('"'):
                continue
            qty = int(a[2]) if len(a) > 2 and re.fullmatch(r'-?\d+', a[2]) else 1
            tail = src[end:src.find(';', end)]
            q = re.search(r'\.quantity\((\d+)\)', tail)
            items[m[1]] = {'name': a[0].strip('"'), 'ids': ids_in(a[1]), 'qty': int(q[1]) if q else max(qty, 1),
                           'tasks': shown_when(m[1])}
        for m in re.finditer(r'(\w+)\.addAlternates\(', src):
            if m[1] in items:
                items[m[1]]['ids'] += [i for i in ids_in(balanced(src, m.end() - 1)[0]) if i not in items[m[1]]['ids']]
        for m in re.finditer(r'(\w+)\s*=\s*(\w+)\.(?:copy\(\)|quantity\((\d+)\))', src):
            if m[2] in items:
                items[m[1]] = dict(items[m[2]], qty=int(m[3]) if m[3] else items[m[2]]['qty'],
                                   tasks=shown_when(m[1]) or items[m[2]]['tasks'])
        groups = {}  # ItemRequirements var -> list of member reqs (one OR group, or AND members)
        for m in re.finditer(r'(\w+)\s*=\s*new ItemRequirements\s*\(', src):
            a = split_args(balanced(src, m.end() - 1)[0])
            is_or = a and a[0] == 'LogicType.OR'
            members = [items[x] for x in (re.match(r'(\w+)', y)[1] for y in a if re.match(r'\w+', y)) if x in items]
            if is_or and members:
                name = next((y.strip('"') for y in a if y.startswith('"')), members[0]['name'])
                tasks = shown_when(m[1]) or (union_tasks(members) if all(mm['tasks'] for mm in members) else [])
                groups[m[1]] = [{'name': name, 'ids': list(dict.fromkeys(i for mm in members for i in mm['ids'])),
                                 'qty': members[0]['qty'], 'tasks': tasks}]
            elif members:
                own = shown_when(m[1])
                groups[m[1]] = [dict(mm, tasks=own or mm['tasks']) for mm in members]

        reqs = {}
        for m in re.finditer(r'\b(\w+)(?:\.quantity\((\d+)\))?', method_body(src, 'getItemRequirements')):
            for r in groups.get(m[1]) or ([items[m[1]]] if m[1] in items else []):
                if not r['ids']:
                    continue  # "Combat gear", "Food": not a specific item
                r = dict(r, qty=int(m[2]) if m[2] else r['qty'])
                k = tuple(sorted(r['ids']))
                prev = reqs.get(k)
                tasks = r['tasks'] if not prev else (union_tasks([prev, r]) if prev.get('tasks') and r['tasks'] else [])
                if not prev or prev['qty'] < r['qty']:
                    reqs[k] = {'name': r['name'], 'ids': r['ids'], 'qty': r['qty'], 'duringQuest': False}
                reqs[k].pop('tasks', None)
                if tasks:
                    reqs[k]['tasks'] = tasks  # needed while any of these diary tasks is not done

        general = method_body(src, 'getGeneralRequirements')
        quest_vars = {v: (q, st) for v, q, st in re.findall(
            r'(\w+)\s*=\s*new QuestRequirement\(\s*QuestHelperQuest\.(\w+)\s*,\s*QuestState\.(\w+)', src)}
        quests = [{'quest': qh_quest[q], 'state': st} for v, (q, st) in quest_vars.items()
                  if re.search(r'\b' + v + r'\b', general) and q in qh_quest]
        quests += [{'quest': qh_quest[q], 'state': st} for q, st in re.findall(
            r'new QuestRequirement\(\s*QuestHelperQuest\.(\w+)\s*,\s*QuestState\.(\w+)', general) if q in qh_quest]
        skills = {}
        for sk, lvl in re.findall(r'new SkillRequirement\(\s*Skill\.(\w+)\s*,\s*(\d+)', general):
            skills[sk] = max(skills.get(sk, 0), int(lvl))
        combat = re.search(r'new CombatLevelRequirement\((\d+)\)', general)
        vb = varbit_consts.get(qvarbits.get(varbit, ''))
        if reqs:
            diaries[title] = {'type': 'diary', 'items': list(reqs.values()), 'skills': skills,
                              'combat': int(combat[1]) if combat else 0,
                              'quests': [dict(t) for t in sorted({tuple(q.items()) for q in quests})],
                              'varbit': vb if vb is not None else -1, 'varbitValue': int(value)}
    return diaries


def union_tasks(reqs):
    found = {}
    for r in reqs:
        for t in r.get('tasks') or []:
            found[json.dumps(t, sort_keys=True)] = t
    return list(found.values())


def quest_requirements(text, quest_consts, self_name):
    """Skills, quest points, combat and prerequisite quests from the wiki's quest 'requirements' text."""
    skills, qp, combat = {}, 0, 0
    for sk, lvl in re.findall(r'data-skill="([^"]+)" data-level="(\d+)"', text or ''):
        sk = sk.upper().replace(' ', '_')
        if sk == 'QUEST_POINTS':
            qp = max(qp, int(lvl))
        elif sk.startswith('COMBAT'):
            combat = max(combat, int(lvl))
        else:
            skills[sk] = max(skills.get(sk, 0), int(lvl))
    states = {}
    for line in (text or '').splitlines():
        line = clean_line(line)  # drops tooltips like "can be started without this requirement"
        started = re.search(r'\bstarted\b|partial', line, re.I)
        for t in LINK.findall(line):
            if key(t) in quest_consts and key(t) != key(self_name):
                q = quest_consts[key(t)]
                states[q] = 'FINISHED' if states.get(q) == 'FINISHED' or not started else 'IN_PROGRESS'
    return {'skills': skills, 'qp': qp, 'combat': combat,
            'quests': [{'quest': q, 'state': st} for q, st in sorted(states.items())]}


GATE = re.compile(r'access|unlock|trade with|services|entry|available to players', re.I)
NOT_GATE = re.compile(r"before|prior to|haven't|no longer", re.I)


def shop_quests(text, quest_consts):
    """Quests a shop page's intro says unlock it ('...after starting [[Zogre Flesh Eaters]]').
    ponytail: sentence keyword heuristic over prose, the wiki has no structured shop requirements.
    Wrong hits go in overrides.json under "shops"."""
    intro = '\n'.join(l for l in (text or '').split('\n') if not l.startswith(('{{', '|', '}}')))
    intro = intro.split('\n==')[0]
    reqs = {}
    for sentence in re.split(r'(?<=\.)\s', intro):
        if not GATE.search(sentence) or NOT_GATE.search(sentence):
            continue
        started = re.search(r'start|partial', sentence, re.I) or (
            re.search(r'during', sentence, re.I) and not re.search(r'complet', sentence, re.I))
        for t in LINK.findall(sentence):
            if key(t) in quest_consts:
                reqs[quest_consts[key(t)]] = 'IN_PROGRESS' if started else 'FINISHED'
    return [{'quest': q, 'state': s} for q, s in sorted(reqs.items())]


def page_texts(titles):
    """{key(title): wikitext}, following redirects (key of the requested title)."""
    out, titles = {}, sorted(set(titles))
    for i in range(0, len(titles), 50):
        part = '|'.join(titles[i:i + 50])
        q = cached('text:' + part, lambda: get({'action': 'query', 'redirects': 1, 'titles': part, 'prop': 'revisions',
                                                'rvprop': 'content', 'rvslots': 'main'})).get('query', {})
        back = {}
        for m in q.get('normalized', []) + q.get('redirects', []):
            back[m['to']] = back.get(m['from'], m['from'])
        for p in q.get('pages', {}).values():
            for r in p.get('revisions', []):
                out[key(back.get(p['title'], p['title']))] = r['slots']['main']['*']
    return out


def main():
    items = bucket('infobox_item', ['page_name', 'item_name', 'item_id'])
    ids_by_key, page_of, name_of = {}, {}, {}
    for row in items:
        ids = [int(i) for i in row.get('item_id') or [] if str(i).isdigit()]
        for k in {key(row['page_name']), key(row.get('item_name') or row['page_name'])}:
            ids_by_key.setdefault(k, [])
            ids_by_key[k] += [i for i in ids if i not in ids_by_key[k]]
        for i in ids:
            page_of.setdefault(i, row['page_name'])
            name_of.setdefault(i, row.get('item_name') or row['page_name'])

    overrides = json.loads(OVERRIDES.read_text('utf-8')) if OVERRIDES.exists() else {}
    quest_rows = bucket('quest', ['page_name', 'items_required', 'requirements'])
    unresolved = set()
    for row in quest_rows:
        parse_items(row.get('items_required'), ids_by_key, unresolved)
    for src, dst in redirects(unresolved).items():
        if dst in ids_by_key:
            ids_by_key.setdefault(src, ids_by_key[dst])
    quest_consts = quest_constants()
    unresolved, tasks = set(), {}
    for row in quest_rows:
        reqs = parse_items(row.get('items_required'), ids_by_key, unresolved)
        for r in reqs:
            r['name'] = name_of.get(r['ids'][0], r['name'])  # canonical name, not the link text
        name = row['page_name']
        items = overrides.get(name, reqs)
        if items:
            tasks[name] = dict(quest_requirements(row.get('requirements'), quest_consts, name),
                               type='quest', items=items, quest=quest_consts.get(key(name)))

    item_consts = int_constants(runelite_source('gameval/ItemID.java'))
    varbit_consts = int_constants(runelite_source('gameval/VarbitID.java'))
    varp_consts = int_constants(runelite_source('gameval/VarPlayerID.java'))
    tasks.update(quest_helper_diaries(item_consts, varbit_consts, varp_consts))

    # Every item a task needs, plus recipe materials/tools a few levels down.
    needed = {i for t in tasks.values() for r in t['items'] for i in r['ids']}
    recipes_by_page, frontier = {}, {page_of[i] for i in needed if i in page_of}
    for _ in range(RECIPE_DEPTH):
        rows = bucket_in('recipe', ['page_name', 'production_json', 'uses_facility', 'uses_tool'], 'page_name', frontier)
        frontier = set()
        for row in rows:
            prod = json.loads(row.get('production_json') or '{}')
            skills = [{'skill': s.get('name'), 'level': int(s['level'])}
                      for s in prod.get('skills') or [] if str(s.get('level', '')).isdigit()]
            facility = next((f for f in row.get('uses_facility') or [] if f), None)
            verb = None
            if not prod.get('output'):
                # No output: gathering at a node, or a use of the item (burning logs, burying bones).
                verb = next((GATHER_VERBS[s['skill']] for s in skills if s['skill'] in GATHER_VERBS), None)
                if not verb or not facility or not row.get('uses_tool'):
                    continue
            mats = []
            for m in prod.get('materials') or []:
                mids = ids_by_key.get(key(m.get('name', '')))
                qty = int(m['quantity']) if str(m.get('quantity', '')).isdigit() else 1
                mats.append({'name': m.get('name'), 'ids': mids, 'qty': qty})
            for t in (row.get('uses_tool') or [])[:1 if verb else None]:  # a node's tools are alternatives
                if t:
                    group = TOOL_GROUPS.get(key(t))
                    ids = [i for n in group for i in ids_by_key.get(key(n), [])] if group else ids_by_key.get(key(t))
                    mats.append({'name': t, 'ids': ids, 'qty': 1, 'tool': True})
            if not mats or any(not m['ids'] for m in mats):
                continue  # unresolvable recipe: skip rather than guess
            makes = str((prod.get('output') or {}).get('quantity', '1'))
            recipes_by_page.setdefault(key(row['page_name']), []).append(
                {'materials': mats, 'facility': facility, 'skills': skills, 'makes': int(makes) if makes.isdigit() else 1,
                 'verb': verb})
            for m in mats:
                for i in m['ids']:
                    if i not in needed:
                        needed.add(i)
                        if i in page_of:
                            frontier.add(page_of[i])
        if not frontier:
            break

    pages = {page_of[i] for i in needed if i in page_of}
    names = {name_of[i] for i in needed if i in name_of}

    spawns = {}
    for row in bucket_in('locline', ['page_name', 'coordinates', 'plane'], 'page_name', pages):
        spawns.setdefault(key(row['page_name']), []).extend(points(row.get('coordinates'), row.get('plane')))

    shop_rows = [r for r in bucket_in('storeline', ['sold_by', 'sold_item', 'store_sell_price', 'store_stock',
                                                    'store_currency'], 'sold_item', names)
                 if r.get('store_currency') == 'Coins' and r.get('store_stock') != '0'
                 and str(r.get('store_sell_price', '')).isdigit() and int(r['store_sell_price']) < 10 ** 8
                 and key(r.get('sold_by') or '') not in {key(s) for s in overrides.get('skipShops', [])}]
    shop_points = {}
    sellers = {r['sold_by'] for r in shop_rows if r.get('sold_by')}
    for row in bucket_in('map', ['page_name', 'features'], 'page_name', sellers):
        shop_points.setdefault(key(row['page_name']), []).extend(feature_points(row.get('features')))
    for row in bucket_in('locline', ['page_name', 'coordinates', 'plane'], 'page_name',
                         {s for s in sellers if key(s) not in shop_points}):
        shop_points.setdefault(key(row['page_name']), []).extend(points(row.get('coordinates'), row.get('plane')))
    shop_reqs = {k: shop_quests(t, quest_consts) for k, t in page_texts(sellers).items()}
    shop_reqs.update({key(k): v for k, v in overrides.get('shops', {}).items()})
    for k, v in sorted(shop_reqs.items()):
        if v:
            print('shop %s needs %s' % (k, ', '.join(q['quest'] + ('' if q['state'] == 'FINISHED' else ' (started)') for q in v)))

    drops, farm = {}, {}
    for row in bucket_in('dropsline', ['page_name', 'drop_json'], 'item_name', pages):
        d = json.loads(row.get('drop_json') or '{}')
        if row['page_name'] == RDT_FARM and d.get('Alt Rarity'):
            # A rare drop table item: Goraks' rate ('#Gems'; '#Full' is a far rarer table) with a ring of wealth ('Alt Rarity').
            if d.get('Dropped from', '').endswith('#Gems') and drop_rate(d['Alt Rarity']):
                farm[key(d.get('Dropped item', ''))] = drop_rate(d['Alt Rarity'])
            continue
        rate = drop_rate(d.get('Rarity'))
        if rate:
            per_item = drops.setdefault(key(d.get('Dropped item', '')), {})
            per_item[row['page_name']] = max(per_item.get(row['page_name'], 0), rate)
    monsters = {m for per_item in drops.values() for m in per_item} | {RDT_FARM}
    monster_level = {}  # lowest combat level over a monster's versions; 0 = unknown
    for row in bucket_in('infobox_monster', ['page_name', 'combat_level'], 'page_name', monsters):
        lvl = row.get('combat_level')
        for v in lvl if isinstance(lvl, list) else [lvl]:
            if str(v or '').isdigit():
                k = key(row['page_name'])
                monster_level[k] = min(monster_level.get(k, 10 ** 6), int(v))
    monster_points = {}
    for row in bucket_in('locline', ['page_name', 'coordinates', 'plane'], 'page_name', monsters):
        monster_points.setdefault(key(row['page_name']), []).extend(points(row.get('coordinates'), row.get('plane')))

    facilities = {f['facility'] for rs in recipes_by_page.values() for f in rs if f['facility']}
    facility_points = {k: list(v) for k, v in FACILITY_FALLBACK.items()}
    for row in bucket_in('locline', ['page_name', 'coordinates', 'plane'], 'page_name', facilities):
        facility_points.setdefault(key(row['page_name']), []).extend(points(row.get('coordinates'), row.get('plane')))
    for facility, pages in FACILITY_PAGES.items():
        for row in bucket_in('locline', ['page_name', 'coordinates', 'plane'], 'page_name', pages):
            facility_points.setdefault(facility, []).extend(points(row.get('coordinates'), row.get('plane')))

    sources = {}
    for i in sorted(needed):
        page, name = key(page_of.get(i, '')), key(name_of.get(i, ''))
        src = {}
        if spawns.get(page):
            src['spawns'] = spawns[page][:MAX_POINTS]
        shops = {}
        for r in shop_rows:
            if key(r['sold_item']) == name and shop_points.get(key(r['sold_by'])):
                shops.setdefault(r['sold_by'], {'name': r['sold_by'], 'price': int(r['store_sell_price']),
                                                 'points': shop_points[key(r['sold_by'])][:MAX_POINTS],
                                                 **({'quests': shop_reqs[key(r['sold_by'])]}
                                                    if shop_reqs.get(key(r['sold_by'])) else {})})
        if shops:
            src['shops'] = sorted(shops.values(), key=lambda s: s['price'])[:MAX_POINTS]
        recs = []
        for rec in recipes_by_page.get(page, []):
            fac = rec['facility']
            recs.append({'materials': [{'name': m['name'], 'ids': m['ids'], 'qty': m['qty'],
                                        **({'tool': True} if m.get('tool') else {})} for m in rec['materials']],
                         'facility': fac, 'facilityPoints': facility_points.get(key(fac), [])[:MAX_POINTS] if fac else [],
                         'skills': rec['skills'], **({'makes': rec['makes']} if rec['makes'] > 1 else {}),
                         **({'verb': rec['verb']} if rec['verb'] else {})})
        recs.sort(key=lambda r: bool(r['facility']) and not r['facilityPoints'])  # unplaceable ones last
        if recs:
            src['recipes'] = recs[:3]
        ds = [{'npc': m, 'rate': round(rate, 6), 'points': monster_points[key(m)][:MAX_POINTS],
               'combat': monster_level.get(key(m), 0)}
              for m, rate in (drops.get(name) or drops.get(page) or {}).items() if monster_points.get(key(m))]
        rdt = farm.get(name) or farm.get(page)
        for applies, preferred, tip in PREFERRED_DROPS:
            if applies(name) and any(key(d['npc']) in preferred for d in ds):
                ds = [dict(d, tip=tip) for d in ds if key(d['npc']) in preferred]
                rdt = None
        ds = sorted((d for d in ds if d['npc'] != RDT_FARM), key=lambda d: -d['rate'])
        # Best rates overall, plus the best a low-level account can kill (Chaos druids, not God Wars bosses).
        low = [d for d in ds if 0 < d['combat'] <= LOW_COMBAT][:MAX_DROPS]
        ds = ds[:MAX_DROPS] + [d for d in low if d not in ds[:MAX_DROPS]]
        if rdt and monster_points.get(key(RDT_FARM)):
            ds.append({'npc': RDT_FARM, 'rate': round(rdt, 6), 'points': monster_points[key(RDT_FARM)][:MAX_POINTS],
                       'combat': monster_level.get(key(RDT_FARM), 0), 'tip': 'wear a ring of wealth'})
        if ds:
            src['drops'] = ds
        if src:
            sources[str(i)] = src

    OUT.parent.mkdir(parents=True, exist_ok=True)
    TMP.write_text(json.dumps({'tasks': tasks, 'sources': sources},
                              separators=(',', ':'), sort_keys=True), 'utf-8')
    print('quests=%d diaries=%d items=%d with_sources=%d (%d KB)' % (
        sum(t['type'] == 'quest' for t in tasks.values()), sum(t['type'] == 'diary' for t in tasks.values()), len(needed), len(sources), TMP.stat().st_size // 1024))
    (CACHE / 'unresolved.txt').write_text('\n'.join(sorted(unresolved)) + '\n', 'utf-8')
    print('unresolved quest links (not items, or need overrides): %d, listed in .cache/unresolved.txt'
          % len(unresolved), file=sys.stderr)


def self_check():
    data = json.loads(TMP.read_text('utf-8'))
    tasks = data['tasks']
    cook = tasks["Cook's Assistant"]
    assert cook['type'] == 'quest' and cook['quest'] == 'COOKS_ASSISTANT', cook
    assert tasks['Recipe for Disaster/Freeing Evil Dave']['quest'] == 'RECIPE_FOR_DISASTER__EVIL_DAVE'
    shield = data['sources'][str(2366)]  # Shield left half: rare drop table, farmed at Goraks
    assert any(d['npc'] == RDT_FARM and d.get('tip') and 1 / 250 < d['rate'] < 1 / 240
               for d in shield.get('drops') or []), shield.get('drops')  # 1/243.75 with a ring of wealth
    air = data['sources'][str(1438)]  # Air talisman: the Abyss, not wizards
    assert {d['npc'] for d in air['drops']} <= {'Abyssal leech', 'Abyssal guardian', 'Abyssal walker'}, air['drops']
    oak = data['sources'][str(8778)]  # Oak plank: the sawmill, not impling drops
    assert any(r['facility'] == 'Sawmill' and r['facilityPoints'] for r in oak.get('recipes') or []), oak.get('recipes')
    oak_logs = data['sources']['1521']['recipes']  # chopped with any axe, never "made" with a tinderbox
    assert oak_logs[0]['verb'] == 'Chop' and oak_logs[0]['facilityPoints'] and len(oak_logs[0]['materials'][0]['ids']) > 5, oak_logs
    assert not any(m['name'] == 'Tinderbox' for r in oak_logs for m in r['materials']), oak_logs
    ranarr = data['sources']['207']['drops']  # grimy ranarr: bosses have better rates, druids must stay
    assert any(d['npc'] == 'Chaos druid' for d in ranarr), ranarr
    print('quests with no RuneLite Quest (never shown as completed):',
          sorted(n for n, t in tasks.items() if t['type'] == 'quest' and not t.get('quest')))
    assert {'egg', 'bucket of milk', 'pot of flour'} <= {r['name'].lower() for r in cook['items']}, cook
    for r in cook['items']:
        assert any(str(i) in data['sources'] for i in r['ids']), r
    assert tasks['Sheep Shearer']['items'][0]['qty'] == 20, tasks['Sheep Shearer']
    lunar = tasks['Lunar Diplomacy']
    assert lunar['skills'].get('CRAFTING') == 61 and {'quest': 'THE_FREMENNIK_TRIALS', 'state': 'FINISHED'} in lunar['quests'], lunar
    assert tasks['Dragon Slayer I']['qp'] == 32
    ardy = tasks['Ardougne Medium Diary']
    assert ardy['type'] == 'diary' and ardy['varbit'] == 4500 and ardy['skills']['MAGIC'] == 51, ardy
    assert {'quest': 'ENLIGHTENED_JOURNEY', 'state': 'FINISHED'} in ardy['quests'], ardy['quests']
    assert any(r['name'] == 'Law runes' and r['ids'] == [563] and r['qty'] == 2 for r in ardy['items']), ardy['items']
    west = {r['name']: r.get('tasks') for r in tasks['Western Provinces Easy Diary']['items']}
    assert west['Bow string'] == west['Oak shortbow (u)'] == [{'varp': west['Bow string'][0]['varp'], 'bit': 10}], west
    assert west['Ogre bow'] and west['Bird snare'], west
    with_tasks = sum(bool(r.get('tasks')) for t in tasks.values() if t['type'] == 'diary' for r in t['items'])
    print('diary items tied to a task: %d of %d' % (with_tasks, sum(len(t['items']) for t in tasks.values() if t['type'] == 'diary')))
    goblin = [d for src in data['sources'].values() for d in src.get('drops', []) if d['npc'] == 'Goblin']
    assert goblin and all(0 < d['combat'] < 20 for d in goblin), goblin[:1]
    assert any(233 in r['ids'] for r in tasks["Eadgar's Ruse"]['items']), 'Pestle and mortar'
    spin = [r for r in data['sources']['1777']['recipes'] if r.get('makes') == 5]
    assert spin and spin[0]['materials'][0]['qty'] == 5, 'Spin Flax makes 5'
    assert {'quest': 'DESERT_TREASURE_I', 'state': 'IN_PROGRESS'} in tasks['Curse of the Empty Lord']['quests']
    assert {'quest': 'THE_RESTLESS_GHOST', 'state': 'IN_PROGRESS'} in tasks['Creature of Fenkenstrain']['quests']
    assert {'quest': 'PRIEST_IN_PERIL', 'state': 'FINISHED'} in tasks['Creature of Fenkenstrain']['quests']
    hammer = data['sources']['2347']
    assert hammer.get('spawns') and hammer.get('shops'), hammer
    assert not data['sources']['1777'].get('shops') and data['sources']['1777'].get('recipes'), 'bow string: spin, skip Uglug'
    locked = {s['name']: s['quests'] for src in data['sources'].values() for s in src.get('shops', []) if s.get('quests')}
    assert locked.get('Oziach (shop)') == [{'quest': 'DRAGON_SLAYER_I', 'state': 'FINISHED'}], locked.get('Oziach (shop)')
    assert not any(s.get('quests') for src in data['sources'].values() for s in src.get('shops', [])
                   if s['name'].startswith('Aubury')), 'Aubury override'
    assert drop_rate('3/128') == 3 / 128 and drop_rate('Always') == 1.0 and drop_rate('1/1,000') == 0.001
    assert head_of('[[Amulet of glory(4)]] (charged)') == '[[Amulet of glory(4)]] '
    assert split_args('"a", List.of(b, c), 3') == ['"a"', 'List.of(b, c)', '3']
    print('self-check ok')


if __name__ == '__main__':
    main()
    self_check()
    TMP.replace(OUT)
    print('->', OUT.relative_to(ROOT))
