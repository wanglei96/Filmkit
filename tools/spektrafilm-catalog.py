"""Export pinned spectral recipes, sharing one Hanatos response per film stock."""
import argparse
import contextlib
import hashlib
import io
import json
import math
from pathlib import Path
import struct
import sys

import importlib.util


def append_scan_look(output, entries, look, film, film_name, scan_name):
    source = Path(__file__).with_name('preset-exp') / (look + '.json')
    fit = json.loads(source.read_text())
    base = next(entry for entry in entries if entry['id'] == fit['base'])
    profile = bytearray((output / base['asset']).read_bytes())
    if struct.unpack_from('<II', profile) != (0x534b4231, 3):
        raise ValueError(f'{look} requires a v3 base profile')
    if 'scan_lut' in fit:
        lut = fit['scan_lut']
        side, values = lut['side'], lut['values']
        if type(side) is not int or not 2 <= side <= 65 or len(values) != side ** 3:
            raise ValueError('invalid scan LUT side or size')
        struct.pack_into('<I', profile, 4, 5)
        profile.extend(struct.pack('<I', side))
        for rgb in values:
            if len(rgb) != 3 or any(not math.isfinite(c) or not 0 <= c <= 1 for c in rgb):
                raise ValueError('invalid scan LUT RGB value')
            profile.extend(struct.pack('<3d', *rgb))
    else:
        coefficients = sum((fit[k] for k in ('hue_turn', 'log_chroma_ratio', 'tone_input', 'tone_output')), [])
        struct.pack_into('<I', profile, 4, 4)
        profile.extend(struct.pack('<42d', *coefficients))
    key = film + '--' + (base['paper'] or 'direct')
    asset = output / (key + '.skp')
    asset.write_bytes(profile)
    entries.append(dict(base, id=key, film=film, filmName=film_name,
                        scanName=scan_name, outputLook=look,
                        base=base['id'], asset=asset.name, sha256=hashlib.sha256(profile).hexdigest()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('upstream', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--refresh', action='store_true')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    spec = importlib.util.spec_from_file_location('fixture', Path(__file__).with_name('spektrafilm-render-fixture.py'))
    fixture = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fixture)
    profiles = [json.loads(p.read_text())['info'] for p in
                sorted((args.upstream / 'src/spektrafilm/data/profiles').glob('*.json'))]
    films = [p for p in profiles if p['stage'] == 'filming']
    papers = [p for p in profiles if p['stage'] == 'printing']
    entries = []
    for film in films:
        direct = film['type'] == 'positive'
        response = args.output / (film['stock'] + '.response')
        for paper in ([next(p for p in papers if p['stock'] == 'kodak_portra_endura')] if direct else papers):
            key = film['stock'] + '--' + ('direct' if direct else paper['stock'])
            path = args.output / (key + '.skp')
            if args.refresh and path.exists():
                path.unlink()
            if not path.exists():
                sys.argv = [str(spec.origin), str(args.upstream), '-', str(path), '--profile-only',
                            '--film', film['stock'], '--paper', paper['stock'], '--response-file', str(response)]
                if direct:
                    sys.argv.append('--direct')
                with contextlib.redirect_stdout(io.StringIO()):
                    fixture.main()
            entries.append(dict(id=key, film=film['stock'], filmName=film['name'],
                                positive=direct, paper='' if direct else paper['stock'],
                                paperName='' if direct else paper['name'],
                                asset=path.name, sha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                                response=response.name, responseSha256=hashlib.sha256(response.read_bytes()).hexdigest()))
            print(key, flush=True)
    append_scan_look(args.output, entries, 'ricoh-negative', 'filmkit_ricoh_negative',
                     '理光负片', 'Provia 100F 直扫 · 理光负片校准')
    append_scan_look(args.output, entries, 'leica-m9', 'filmkit_leica_m9',
                     '徕卡一瞬', 'M9 原厂 Normal · Ektachrome 100 直扫')
    append_scan_look(args.output, entries, 'ricoh-positive', 'filmkit_ricoh_positive',
                     '理光正片', 'Provia 100F 直扫 · 理光正片校准')
    manifest = dict(schema=3, upstream='3bb2c2d2801ff68b92019cf1dbcbb133d60832bc',
                    author='Andrea Volpato', license='CC BY-SA 4.0',
                    modification='FP64 runtime recipe export; shared per-stock Hanatos response; no image pixels',
                    profiles=entries)
    (args.output / 'catalog.json').write_text(json.dumps(manifest, ensure_ascii=True, indent=2) + '\n')


if __name__ == '__main__':
    main()
