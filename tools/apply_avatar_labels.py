#!/usr/bin/env python3
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]
LABELS_PATH = pathlib.Path('/Users/netanelgilad/Downloads/avatar_layer_labels.json')
MAP_PATH = ROOT / 'tools' / 'avatar_anatomy_map.json'

DROP_PATTERNS = [
    r'\benvironment\b',
    r'\bchair\b',
    r'\btable\b',
    r'hand\s*rest',
    r'koltuk',
    r'fiskos',
]

GROUP_RULES = [
    ('face', [r'\bface\b', r'face background']),
    ('mouth', [r'\bmouth\b']),
    ('eye', [r'\beye\b', r'white background of the eye']),
    ('pupil', [r'\bpupil\b']),
    ('eyelid', [r'\beyelid\b']),
    ('eyebrow', [r'\beyebrow\b']),
    ('cheek', [r'\bcheek', r'cheeks']),
    ('hair', [r'\bhair\b']),
    ('torso', [r'\btorso\b']),
    ('arm', [r'\barm\b', r'shoulder']),
    ('highlight', [r'\bhighlight\b']),
]


def matches_any(text: str, patterns):
    return any(re.search(p, text, re.IGNORECASE) for p in patterns)


def main():
    labels_payload = json.loads(LABELS_PATH.read_text(encoding='utf-8'))
    labels = labels_payload.get('labels_by_layer_id', {})

    drop_layer_ids = []
    part_groups = {k: [] for k, _ in GROUP_RULES}
    part_groups['environment'] = []
    part_groups['other'] = []

    for layer_id_str, label in labels.items():
        if not label:
            continue
        try:
            layer_id = int(layer_id_str)
        except ValueError:
            continue

        norm = str(label).strip().lower()
        if matches_any(norm, DROP_PATTERNS):
            drop_layer_ids.append(layer_id)
            part_groups['environment'].append(layer_id)
            continue

        matched = False
        for group, patterns in GROUP_RULES:
            if matches_any(norm, patterns):
                part_groups[group].append(layer_id)
                matched = True
                break

        if not matched:
            part_groups['other'].append(layer_id)

    map_payload = {
        'version': 2,
        'source': labels_payload.get('source', 'android-app/app/src/main/assets/avatar_source_base.json'),
        'drop_layer_ids': sorted(set(drop_layer_ids)),
        'part_groups': {k: sorted(set(v)) for k, v in part_groups.items() if v},
        'labels_by_layer_id': {str(int(k)): v for k, v in labels.items()},
    }

    MAP_PATH.write_text(json.dumps(map_payload, indent=2, ensure_ascii=False), encoding='utf-8')
    print('wrote', MAP_PATH)
    print('drop_layer_ids', map_payload['drop_layer_ids'])


if __name__ == '__main__':
    main()
