#!/usr/bin/env python3
"""
The strings that have been checked in each language, as app/src/test/resources/i18n/reviewed-hashes.json.

A PROD build packages a language only when every one of its strings is in that set (app/build.gradle.kts,
checkReviewedStrings). A string is read as a pair: its English and its translation, so a change
to either reopens it. The hash is SHA-256 over "<name>\\n<English raw>\\n<translation raw>", raw texts as the XML has
them, escapes included; a plural item's name is "<name>#<quantity>", and a quantity English has no form of (many)
is paired with English's "other". The first 16 hex digits are kept.

  tools/reviewed-strings.py pending [<lang>]                        the keys not checked yet, per language
  tools/reviewed-strings.py clear <lang> --at <sha> [--except k,k]  <lang> was checked at <sha>: add its pairs
      [--only k,k | --only-from <tsv>]                            ...or only those keys (a plural's name takes its items)
  tools/reviewed-strings.py tsv <lang> <since> <file>               what is left to check in <lang>, as a TSV

Only this tool writes the file.
"""
import hashlib
import json
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, 'app', 'src', 'main', 'res')
FILE = os.path.join(ROOT, 'app', 'src', 'test', 'resources', 'i18n', 'reviewed-hashes.json')
FOLDERS = {'de': 'values-de', 'es': 'values-es', 'fr': 'values-fr', 'ja': 'values-ja', 'ko': 'values-ko',
           'pt': 'values-pt', 'zh': 'values-b+zh+Hans'}


def texts(xml_texts):
    """name (a plural item's as name#quantity) -> raw text, from the strings files' contents."""
    out = {}
    for text in xml_texts:
        for m in re.finditer(r'<string name="([^"]+)"([^>]*)>(.*?)</string>', text, re.S):
            if 'translatable="false"' not in m.group(2):
                out[m.group(1)] = m.group(3)
        for p in re.finditer(r'<plurals name="([^"]+)"[^>]*>(.*?)</plurals>', text, re.S):
            for it in re.finditer(r'<item quantity="([^"]+)">(.*?)</item>', p.group(2), re.S):
                out[f'{p.group(1)}#{it.group(1)}'] = it.group(2)
    return out


def english_for(key, english):
    """The English a translated key pairs with: its own, else (a quantity English lacks) its plural's "other"."""
    if key in english:
        return english[key]
    if '#' in key:
        return english.get(key.split('#')[0] + '#other', '')
    return ''


def digest(name, en, tr):
    return hashlib.sha256(f'{name}\n{en}\n{tr}'.encode('utf-8')).hexdigest()[:16]


def pairs(english, translated):
    return {k: digest(k, english_for(k, english), raw) for k, raw in translated.items()}


def files_now(folder):
    where = os.path.join(RES, folder)
    names = sorted(n for n in os.listdir(where) if n.startswith('strings') and n.endswith('.xml'))
    return [open(os.path.join(where, n), encoding='utf-8').read() for n in names]


def files_at(sha, folder):
    listing = subprocess.run(['git', '-C', ROOT, 'ls-tree', '--name-only', sha, f'app/src/main/res/{folder}/'],
                             capture_output=True, text=True, check=True).stdout.split()
    paths = sorted(p for p in listing if os.path.basename(p).startswith('strings') and p.endswith('.xml'))
    return [subprocess.run(['git', '-C', ROOT, 'show', f'{sha}:{p}'], capture_output=True, text=True, check=True).stdout
            for p in paths]


def load():
    if not os.path.exists(FILE):
        return {'languages': {lang: [] for lang in FOLDERS}, 'verified': {}}
    return json.load(open(FILE, encoding='utf-8'))


def save(doc):
    doc['about'] = ("The strings that have been checked in each language, as English-and-translation pairs: SHA-256 "
                    "over '<name>\\n<English raw>\\n<translation raw>' (a plural item's name is '<name>#<quantity>', "
                    "a quantity English lacks pairs with its 'other'), first 16 hex digits. A PROD build packages a "
                    "language only with every pair in its set (app/build.gradle.kts, checkReviewedStrings). Written "
                    "by tools/reviewed-strings.py only.")
    doc['languages'] = {lang: sorted(set(v)) for lang, v in sorted(doc['languages'].items())}
    with open(FILE, 'w', encoding='utf-8') as out:
        json.dump({'about': doc['about'], 'verified': doc.get('verified', {}), 'languages': doc['languages']}, out,
                  ensure_ascii=False, indent=1)
        out.write('\n')


def pending(doc, lang):
    known = set(doc['languages'].get(lang, []))
    now = pairs(texts(files_now('values')), texts(files_now(FOLDERS[lang])))
    return sorted(k for k, h in now.items() if h not in known)


def main(argv):
    doc = load()
    if argv[:1] == ['pending']:
        for lang in (argv[1:] or FOLDERS):
            keys = pending(doc, lang)
            print(f'{lang}: {len(keys)} not read' + (f': {", ".join(keys)}' if keys and argv[1:] else ''))
        return 0
    if argv[:1] == ['clear']:
        lang, sha = argv[1], argv[argv.index('--at') + 1]
        skip = set(argv[argv.index('--except') + 1].split(',')) if '--except' in argv else set()
        at = pairs(texts(files_at(sha, 'values')), texts(files_at(sha, FOLDERS[lang])))
        only = None
        if '--only' in argv:
            only = set(argv[argv.index('--only') + 1].split(','))
        if '--only-from' in argv:
            rows = open(argv[argv.index('--only-from') + 1], encoding='utf-8').read().splitlines()[1:]
            only = {r.split('\t')[0] for r in rows if r.strip()}
        if only is not None:
            # A plural's name stands for all its items; anything not named is left as it is.
            missing = sorted(k for k in only if k not in at and not any(a.startswith(k + '#') for a in at))
            if missing:
                print(f'not in {lang} at {sha}: {", ".join(missing)}')
                return 1
            skip |= {k for k in at if k not in only and k.split('#')[0] not in only}
        doc['languages'].setdefault(lang, [])
        doc['languages'][lang] += [h for k, h in at.items() if k not in skip]
        doc.setdefault('verified', {})[lang] = (sha + (f' (only {len(at) - len(skip & set(at))} keys)' if only is not None else '')
                                                + (f' (except {",".join(sorted(skip))})' if skip and only is None else ''))
        save(doc)
        print(f'{lang}: {len(at) - len(skip & set(at))} pairs read at {sha}')
        return 0
    if argv[:1] == ['tsv']:
        lang, since, path = argv[1], argv[2], argv[3]
        keys = pending(doc, lang)
        en_now, en_then = texts(files_now('values')), texts(files_at(since, 'values'))
        now, then = texts(files_now(FOLDERS[lang])), texts(files_at(since, FOLDERS[lang]))
        rows = ['\t'.join(['key', 'english', f'at {since}', 'now', 'why'])]
        clean = lambda s: (s or '').replace('\t', ' ').replace('\n', ' ')
        for k in keys:
            english = english_for(k, en_now)
            if k not in then:
                why = 'new'
            else:
                changed = [w for w, did in (('English changed', english_for(k, en_then) != english),
                                            ('translation changed', then.get(k) != now.get(k))) if did]
                why = ', '.join(changed) or 'not read yet'
            rows.append('\t'.join([k, clean(english), clean(then.get(k)), clean(now.get(k)), why]))
        open(path, 'w', encoding='utf-8').write('\n'.join(rows) + '\n')
        print(f'{lang}: {len(keys)} rows in {path}')
        return 0
    print(__doc__)
    return 2


sys.exit(main(sys.argv[1:]))
