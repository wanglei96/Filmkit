#!/usr/bin/env python3
"""Extract verified M9 1.216 colour data without fitting or resampling.

The binary provenance is verified independently. Matrix/curve selection and DSP
semantics follow PhotonCamera 721d6c7c; they are not firmware execution evidence.
Only the known firmware digest/layout is accepted, rather than guessing offsets.
"""
import argparse
import csv
import hashlib
import json
import struct
from collections import Counter
from pathlib import Path


FIRMWARE_SHA = 'c3d30d7124abe6a3674cf2095719c178454b8773b1454cb70cf54ae468024da4'
DECODED_SHA = '4f962bb7799ad9a6745ab36c2a3ba59757bfcbd205f50472ddf1b904a5756d20'
LUT_SHA = '25debaf581d3fdbeca6ad7c6426ca5d9e597b98856c540ceddcc912b79409d8d'
PC_COMMIT = '721d6c7c169cf3c1810e115e1da6c27f4f04bdd0'
SHARP_LUT_SHA = 'a9c60000a8ec60ce922f8715436aa45223988f16c5b00fbfc417e546cdf7a8eb'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def leaves(data, start=0, length=None, parent=''):
    length = len(data) if length is None else length
    if length < 12 or data[start:start + 4] != b'PWAD':
        raise ValueError('Invalid PWAD header')
    count, directory = struct.unpack_from('<II', data, start + 4)
    if directory + count * 16 > length:
        raise ValueError('PWAD directory outside container')
    for i in range(count):
        offset, size, raw_name = struct.unpack_from('<II8s', data, start + directory + 16 * i)
        if offset + size > length:
            raise ValueError('PWAD member outside container')
        # Fixed-width C strings contain unrelated bytes after their first NUL.
        name = parent + raw_name.split(b'\0', 1)[0].decode('latin-1')
        position = start + offset
        if data[position:position + 4] == b'PWAD':
            yield from leaves(data, position, size, name + '/')
        else:
            yield name, position, size


def extract_sharpening(payload):
    """Return original BF561 mode IDs and signed residual tables."""
    menu_count, entry_count = struct.unpack_from('<II', payload, 0x5f0)
    iso_count, = struct.unpack_from('<I', payload, 0xac)
    if (menu_count, entry_count, iso_count) != (32, 2050, 13):
        raise ValueError('Unexpected M9 sharpening table dimensions')
    iso_bytes = payload[0xb0:0xb0 + iso_count * 4]
    iso = struct.unpack('<13I', iso_bytes)
    if iso != (160, 200, 250, 320, 400, 500, 640, 800, 1000, 1280, 1600, 2000, 2500):
        raise ValueError('Unexpected M9 sharpening ISO sequence')
    modes = struct.unpack_from('<65I', payload, 0x5f8)
    luts = payload[0xacf8:0xacf8 + 2 * entry_count * iso_count]
    if len(modes) != 65 or any(not 1 <= mode <= 7 for mode in modes):
        raise ValueError('Invalid M9 sharpening mode table')
    if digest(luts) != SHARP_LUT_SHA:
        raise ValueError('M9 sharpening LUT digest mismatch')
    return iso, modes, luts


def extract(path, out):
    source = path.read_bytes()
    if digest(source) != FIRMWARE_SHA:
        raise ValueError('Unsupported firmware: expected official M9 1.216 digest')
    key = bytes(Counter(source[i::1021]).most_common(1)[0][0] for i in range(1021))
    decoded = bytes(v ^ key[i % len(key)] for i, v in enumerate(source))
    if digest(decoded) != DECODED_SHA:
        raise ValueError('Decoded firmware digest mismatch')
    members = list(leaves(decoded))
    name, offset, size = next(row for row in members if row[0] == 'LUTS/PROCESS/LUTS')
    payload = decoded[offset:offset + size]
    if digest(payload) != LUT_SHA or size != 427744:
        raise ValueError('Colour data digest/length mismatch')
    version, curve_offset, matrix_offset, calibration_offset = struct.unpack_from('<4I', payload)
    if (version, curve_offset, matrix_offset, calibration_offset) != (13, 0xcf8, 0xb44, 0xcd0):
        raise ValueError('Unsupported colour data layout')
    if struct.unpack_from('<II', payload, 0x18) != (20, 2048):
        raise ValueError('Unexpected curve dimensions')
    matrices = []
    for index in range((calibration_offset - matrix_offset) // 36):
        coefficients = struct.unpack_from('<18h', payload, matrix_offset + index * 36)
        branches = [[list(coefficients[b * 9 + r * 3:b * 9 + r * 3 + 3]) for r in range(3)] for b in range(2)]
        for branch in branches:
            if any(sum(abs(c) for c in row) * 16383 > 2147483647 for row in branch):
                raise ValueError('DSP MAC would overflow int32')
        matrices.append({'index': index, 'red_ge_green': branches[0], 'red_lt_green': branches[1]})
    calibration = []
    for slot in range(2):
        values = struct.unpack_from('<10h', payload, calibration_offset + slot * 20)
        calibration.append({'illuminant': values[0], 'xyz_to_camera_divisor': 10000,
                            'xyz_to_camera_int16': [list(values[1 + r * 3:4 + r * 3]) for r in range(3)]})
    curves = [list(payload[curve_offset + i * 2048:curve_offset + (i + 1) * 2048]) for i in range(20)]
    standard = curves[2]
    if standard[0] != 0 or standard[-1] != 255 or any(a > b for a, b in zip(standard, standard[1:])):
        raise ValueError('Standard curve endpoints/monotonicity mismatch')
    out.mkdir(parents=True, exist_ok=True)
    # FKM1 v1: exact integer tables plus both calibration records, no fitting.
    profile = struct.pack('<4Id18h', 0x314d4b46, 1, 2, 0, 0.0,
        *sum(matrices[2]['red_ge_green'], []), *sum(matrices[2]['red_lt_green'], []))
    profile += payload[calibration_offset:calibration_offset + 40]
    profile += bytes(standard)
    assert len(profile) == 2148
    (out / 'leica-m9-firmware.fkd').write_bytes(profile)
    controls = payload[matrix_offset:matrix_offset + 5 * 36] + payload[curve_offset:curve_offset + 5 * 2048]
    (out / 'leica-m9-controls.bin').write_bytes(controls)
    iso, sharp_modes, sharp_luts = extract_sharpening(payload)
    (out / 'leica-m9-sharpening-luts.bin').write_bytes(sharp_luts)
    (out / 'leica-m9-native.bin').write_bytes(bytes(sharp_modes) + sharp_luts)
    with (out / 'tone-curves.csv').open('w', newline='') as file:
        writer = csv.writer(file)
        writer.writerow(['11bit_index'] + [f'curve_{i}_uint8' for i in range(20)])
        writer.writerows([i] + [curve[i] for curve in curves] for i in range(2048))
    report = {
        'status': 'EXTRACTED_AND_VERIFIED',
        'fkm1_sha256': digest(profile),
        'controls_sha256': digest(controls),
        'sharpening': {
            'iso': iso,
            'mode_ids_by_menu_setting': [list(sharp_modes[i:i + len(iso)])
                                         for i in range(0, len(sharp_modes), len(iso))],
            'raw_lut_offset': '0xacf8',
            'raw_lut_entries_per_iso': 2050,
            'raw_lut_sha256': digest(sharp_luts),
            'bf561_loader': '0xfeb11f10',
            'bf561_wrapper': '0xffa03d90',
            'bf561_kernel': '0xffa018b0',
        },
        'firmware_path': str(path.resolve()), 'firmware_sha256': digest(source),
        'decoded_sha256': digest(decoded), 'xor_period': 1021, 'xor_key_sha256': digest(key),
        'member': {'name': name, 'offset': offset, 'bytes': size, 'sha256': digest(payload)},
        'evidence_boundary': 'Bytes/layout verified locally; DSP interpretation follows cited PC source. No independent M9 DSP emulation or complete JPEG-engine reproduction.',
        'interpretation_source_commit': PC_COMMIT,
        'calibration': calibration, 'all_matrix_pairs': matrices,
        'standard_srgb': {'matrix_index': 2, 'curve_index': 2, 'matrix': matrices[2],
            'curve_length': 2048, 'curve_sha256': digest(bytes(standard)),
            'curve_uint8': standard},
        'exact_colour_stage': ['WB M9 camera RGB, exposed upstream',
            'floor(clamp(rgb,0,1)*16383)', 'branch on quantized R >= G',
            'signed integer matrix MAC, arithmetic >>16', 'clip index to [0,2047]',
            'lookup original uint8 without interpolation; divide by 255',
            'output encoded sRGB; decode if subsequent stages require linear RGB'],
        'integration_required': ['same-frame source neutral + source calibration -> scene white',
            'retain vendor CCM -> linear Rec.2020; invert target M9 CM/adaptation/WB transform',
            'identical integer stage for CPU/GPU; frozen still/retry metadata',
            'HDR response and preview/display encoding contract'],
        'curve_tables_csv_sha256': digest((out / 'tone-curves.csv').read_bytes()),
    }
    (out / 'extraction.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: report[k] for k in ('status', 'firmware_sha256', 'member', 'calibration')}, indent=2))
    print('Standard sRGB matrices:', matrices[2])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('firmware', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    extract(args.firmware, args.output)
