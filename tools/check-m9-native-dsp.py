#!/usr/bin/env python3
"""Execute selected M9 1.216 firmware functions in the GNU/ADI Blackfin core.

Requires an explicitly supplied checkout of op1emu/bfin_sim at SIM_COMMIT.
All firmware execution is bounded, offline, and isolated in the runner's RAM.
This checks actual instructions, not a second transcription as an oracle.
It does not boot M9 firmware or establish full-camera/JPEG equivalence.
"""
import argparse
import ctypes as C
import hashlib
import importlib.util
import json
from pathlib import Path
import random
import struct
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SIM_COMMIT = '9535b7ef5bb0a49ac554603c343eb3b339942ce0'
SP, STOP = 0xf00000, 0x100


class DSP:
    def __init__(self, library, code):
        self.lib = C.CDLL(str(library.resolve()))
        self.lib.m9_write.argtypes = [C.c_uint32, C.c_void_p, C.c_uint]
        self.lib.m9_read.argtypes = [C.c_uint32, C.c_void_p, C.c_uint]
        self.lib.m9_reg.argtypes = [C.c_uint, C.c_uint32]
        self.lib.m9_run.argtypes = [C.c_uint32, C.c_uint]
        self.lib.m9_pc.restype = C.c_uint32
        self.code = code

    def reset(self):
        self.lib.m9_reset()
        for addr, data in self.code:
            self.write(addr, data)

    def write(self, addr, data):
        if self.lib.m9_write(addr, data, len(data)) != 0:
            raise ValueError(f'unmapped write {addr:#x}')

    def read(self, addr, size):
        out = C.create_string_buffer(size)
        if self.lib.m9_read(addr, out, size) != 0:
            raise ValueError(f'unmapped read {addr:#x}')
        return out.raw

    def words(self, addr, *values):
        self.write(addr, struct.pack('<' + 'I' * len(values), *values))

    def run(self, entry, *regs, limit=2_000_000):
        for i, value in enumerate(regs):
            self.lib.m9_reg(i, value)
        steps = self.lib.m9_run(entry, limit)
        if steps < 0:
            raise RuntimeError(f'Blackfin fault {steps} at {self.lib.m9_pc():#x}')
        return steps


def firmware_members(path):
    spec = importlib.util.spec_from_file_location('m9_extract', ROOT/'tools/extract-m9-firmware.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    source = path.read_bytes()
    if module.digest(source) != module.FIRMWARE_SHA:
        raise ValueError('Expected verified M9 1.216 firmware')
    from collections import Counter
    key = bytes(Counter(source[i::1021]).most_common(1)[0][0] for i in range(1021))
    decoded = bytes(v ^ key[i % 1021] for i, v in enumerate(source))
    if module.digest(decoded) != module.DECODED_SHA:
        raise ValueError('Decoded firmware mismatch')
    return {name: decoded[off:off+size] for name, off, size in module.leaves(decoded)}


def boot_segments(blob):
    pos, result = 4, []
    while pos < len(blob):
        addr, size, flags = struct.unpack_from('<IIH', blob, pos)
        pos += 10
        if flags & 1:
            continue
        if flags not in (0x28, 0x30):
            result.append((addr, blob[pos:pos+size]))
        pos += size
    if pos != len(blob):
        raise ValueError('Truncated BF561 image')
    return result


def check_wb(dsp):
    rng = random.Random(20261203)
    count = steps = 0
    # Four unit/non-unit dispatcher branches, plus a missing-unit error path.
    for gains in [(16384,32768,24576), (32768,16384,24576), (32768,24576,16384),
                  (16384,16384,16384), (32768,24576,8192)]:
        for pedestal in [0,44,624]:
            w, h, margin = 20, 18, 2
            data = [rng.randrange(16384) for _ in range(w*h)]
            data[:8] = [0,1,43,44,623,624,16382,16383]
            expected = data.copy()
            # The verified path has one unit gain and leaves that CFA phase
            # untouched. If none equals unity, firmware clears the active quad.
            active = 0 if gains[0] == 16384 else 1 if gains[1] == 16384 else 2 if gains[2] == 16384 else -1
            for y in range(margin, h-margin):
                for x in range(margin, w-margin):
                    c = (0,1,1,2)[(y%2)*2+x%2]
                    if active == -1:
                        expected[y*w+x] = 0
                    elif gains[c] != 16384:
                        expected[y*w+x] = min(16383, max(0, pedestal + ((data[y*w+x]-pedestal)*gains[c] >> 14)))
            dsp.reset()
            dsp.write(0x200000, struct.pack('<'+'H'*len(data), *data))
            dsp.words(0x300000, *gains)
            dsp.words(SP+12, 0x300000, margin, pedestal)
            steps += dsp.run(0xffa02e90, w, h, 0x200000)
            actual = list(struct.unpack('<'+'H'*len(data), dsp.read(0x200000, len(data)*2)))
            if actual != expected:
                i = next(i for i,(a,b) in enumerate(zip(actual,expected)) if a!=b)
                raise AssertionError(f'WB gains={gains} black={pedestal} pixel={divmod(i,w)} {actual[i]} != {expected[i]}')
            count += len(data)
    return {'compared_samples':count, 'executed_instructions':steps, 'cases':15}


def check_wb_request_pipeline(dsp):
    """Follow BF547 request canonicalization into BF561 Bayer processing."""
    request_addr, calibration_addr, preset_addr = 0x200000, 0x300000, 0x400000
    scratch_addr, processing_addr, mosaic_addr, expanded_addr = 0x500000, 0x600000, 0x700000, 0x710000
    width, height, margin, pedestal = 20, 18, 2, 44
    vectors = [(16383, 16384, 16385), (16382, 16384, 16386),
               (16385, 28000, 33000), (32768, 16383, 24000), (30000, 23000, 16384),
               (16382, 28000, 33000), (0, 16384, 65535)]
    levels = [0, 43, 44, 45, 1024, 4096, 8100, 8192, 12000, 16382, 16383]
    data = [levels[(x + 3*y) % len(levels)] for y in range(height) for x in range(width)]
    steps, compared, changed_by_snap = 0, 0, 0
    for gains in vectors:
        dsp.reset()
        request = bytearray(33)
        request[0x09] = 4
        request[0x0f:0x15] = struct.pack('<3H', *gains)
        request[0x19] = 2  # Use request's gains; +0x1c=0 bypasses custom-WB calculation.
        dsp.write(request_addr, bytes(request))
        dsp.words(SP+12, preset_addr, scratch_addr)
        steps += dsp.run(0xaba68, request_addr, calibration_addr, 0)
        expected_gains = tuple(16384 if gain in (16383, 16385) else gain for gain in gains)
        changed_by_snap += sum(a != b for a, b in zip(gains, expected_gains))
        packed_gains = struct.pack('<3H', *expected_gains)
        if dsp.read(request_addr+0xf, 6) != packed_gains:
            raise AssertionError(f'BF547 request gain canonicalization: {gains=}')
        steps += dsp.run(0xfeb167e0, request_addr, processing_addr)
        if dsp.read(processing_addr+0x230, 6) != packed_gains:
            raise AssertionError(f'BF561 request gain decode: {gains=}')
        # Run expands these three unsigned 16-bit values to 32-bit before Process_WB.
        dsp.words(expanded_addr, *struct.unpack('<3H', dsp.read(processing_addr+0x230, 6)))
        dsp.write(mosaic_addr, struct.pack(f'<{len(data)}H', *data))
        dsp.words(SP+12, expanded_addr, margin, pedestal)
        steps += dsp.run(0xffa02e90, width, height, mosaic_addr)
        expected = data.copy()
        for y in range(margin, height-margin):
            for x in range(margin, width-margin):
                i = y*width + x
                gain = expected_gains[(0, 1, 1, 2)[(y%2)*2+x%2]]
                expected[i] = (0 if 16384 not in expected_gains else
                               min(16383, max(0, pedestal + ((data[i]-pedestal)*gain >> 14))))
        actual = struct.unpack(f'<{len(data)}H', dsp.read(mosaic_addr, len(data)*2))
        if actual != tuple(expected):
            i = next(i for i, (got, want) in enumerate(zip(actual, expected)) if got != want)
            raise AssertionError(f'BF547/BF561 WB pipeline: {gains=} {divmod(i, width)} {actual[i]} != {expected[i]}')
        compared += len(data)
    return {'cases':len(vectors), 'compared_samples':compared, 'gain_codes_snapped_to_unity':changed_by_snap,
            'executed_instructions':steps}

def check_dng_wb(dsp, path):
    import numpy as np
    import rawpy

    with rawpy.imread(str(path)) as dng:
        raw = dng.raw_image_visible.astype(np.int32)
        phase = dng.raw_colors_visible[:2, :2].copy()
        names = [chr(channel) for channel in dng.color_desc]
        black_by_index = dng.black_level_per_channel
        white_by_index = dng.camera_white_level_per_channel or [dng.white_level]*4
        as_shot = np.array(dng.camera_whitebalance[:3])
        white = dng.white_level
    if not np.all(np.isfinite(as_shot) & (as_shot > 0)):
        raise ValueError(f'Missing captured white balance: {path}')
    if sorted(names[index] for index in phase.flat) != ['B', 'G', 'G', 'R']:
        raise ValueError(f'Expected Bayer input: {path}')

    unity = 1 << 14
    gains = np.floor(as_shot / as_shot[1] * unity).astype(np.int64)
    if gains.min() < 1 or gains.max() > 65535:
        raise ValueError(f'Captured gains outside the diagnostic Q14 range: {path}')
    common = (unity*unity)//min(gains[0], gains[2]) if gains.min() < unity else unity
    request = np.minimum(65536, np.maximum(unity, (gains*common) >> 14)) & 65535

    # Diagnostic domain mapping, anchored at the recorded black and white for
    # every phase. Native 14-bit M9 files with a shared pedestal map identically.
    pedestal = int(np.median([black_by_index[index] for index in phase.flat])*16383//white)
    codes = np.empty(raw.shape, dtype=np.int32)
    expected = np.empty_like(codes)
    channels = 'RGB'
    upper = dict.fromkeys(channels, 0)
    lower = dict.fromkeys(channels, 0)
    counts = dict.fromkeys(channels, 0)
    for row, col in np.ndindex(2, 2):
        index = phase[row, col]
        channel = names[index]
        black, phase_white = black_by_index[index], white_by_index[index]
        if phase_white <= black:
            raise ValueError(f'Invalid black or white metadata: {path}')
        signal = raw[row::2, col::2] - black
        values = np.clip(pedestal + signal*(16383-pedestal)//(phase_white-black), 0, 16383)
        gain = request[channels.index(channel)]
        scaled = pedestal + (((values-pedestal)*gain) >> 14) if gain != unity else values
        codes[row::2, col::2] = values
        expected[row::2, col::2] = np.clip(scaled, 0, 16383)
        upper[channel] += int(np.count_nonzero(scaled > 16383))
        lower[channel] += int(np.count_nonzero(scaled < 0))
        counts[channel] += values.size

    row_phase, col_phase = next((row, col) for row, col in np.ndindex(2, 2)
                                if names[phase[row, col]] == 'R')
    height, width = raw.shape
    window_width, window_height, margin = 20, 18, 2
    if width <= window_width or height <= window_height:
        raise ValueError(f'DNG smaller than diagnostic window: {path}')
    steps = samples = 0
    for depth in (0, 1, 2, 3, 4):
        row = (((height-window_height-2)*depth//4) & ~1) + row_phase
        for across in (0, 1, 2, 3, 4):
            col = (((width-window_width-2)*across//4) & ~1) + col_phase
            box = np.s_[row:row+window_height, col:col+window_width]
            tile = codes[box].astype('<u2')
            want = tile.copy()
            active = np.s_[margin:-margin, margin:-margin]
            want[active] = expected[box][active]
            dsp.reset()
            dsp.write(0x200000, tile.tobytes())
            dsp.words(0x300000, *(int(gain) for gain in request))
            dsp.words(SP+12, 0x300000, margin, pedestal)
            steps += dsp.run(0xffa02e90, window_width, window_height, 0x200000)
            if dsp.read(0x200000, tile.nbytes) != want.tobytes():
                raise AssertionError(f'DNG WB mismatch: {path.name}, row={row}, col={col}')
            samples += tile.size
    with path.open('rb') as raw_file:
        digest = hashlib.file_digest(raw_file, 'sha256').hexdigest()
    return {'filename':path.name, 'sha256':digest,
            'width':width, 'height':height, 'white':white, 'input_black':black_by_index,
            'input_phase':[[names[index] for index in row] for row in phase],
            'diagnostic_pedestal':pedestal, 'q14_gains':request.tolist(), 'common_q14':int(common),
            'mosaic_samples_by_channel':counts, 'strict_over_white_by_channel':upper,
            'strict_under_zero_by_channel':lower, 'compared_samples':samples,
            'executed_instructions':steps}


def check_iso_requests(dsp, luts):
    request_addr, processing_addr, luts_addr = 0x200000, 0x300000, 0x400000
    iso_table = struct.unpack_from('<13I', luts, 0xb0)
    curve_offset, = struct.unpack_from('<I', luts, 4)
    curve_stride, = struct.unpack_from('<I', luts, 0x1c)
    steps, cases = 0, []
    for request_iso in range(17):
        dsp.reset()
        request = bytearray(33)
        request[9] = request_iso
        request[0xa] = 2
        request[0xc] = 4
        request[0xf:0x15] = struct.pack('<3H', 17392, 16384, 30156)
        dsp.write(request_addr, bytes(request))
        steps += dsp.run(0xfeb167e0, request_addr, processing_addr)
        expected_index = max(0, request_iso-4)
        expected_special = int(request_iso == 1)
        index, = struct.unpack('<I', dsp.read(processing_addr+0x78, 4))
        special, = struct.unpack('<I', dsp.read(processing_addr+0x7a0, 4))
        if index != expected_index or special != expected_special:
            raise AssertionError(f'Unexpected ISO index or tone group: {request_iso=}')
        if dsp.read(processing_addr+0x230, 6) != request[0xf:0x15]:
            raise AssertionError(f'Packed white-balance gains did not reach processing state: {request_iso=}')

        tone_config = processing_addr+0x780
        dsp.words(tone_config, luts_addr, curve_offset)
        dsp.words(tone_config+0x38, curve_stride)
        steps += dsp.run(0xfeb15d54, tone_config)
        tone_pointer, = struct.unpack('<I', dsp.read(tone_config+0x24, 4))
        curve_index = (tone_pointer-luts_addr-curve_offset)//curve_stride
        if tone_pointer != luts_addr+curve_offset+(2+10*special)*curve_stride:
            raise AssertionError(f'Unexpected original Standard curve: {request_iso=}')
        cases.append({'request_iso_code':request_iso, 'table_index':index, 'table_iso':iso_table[index],
                      'special_tone_group':bool(special), 'standard_curve_index':curve_index})
    return {'cases':cases, 'executed_instructions':steps}


def check_sharp(dsp, luts):
    iso = struct.unpack_from('<13I', luts, 0xb0)
    modes = struct.unpack_from('<65I', luts, 0x5f8)
    source, table, config, border_addr = 0x400000, 0xffb08000, 0x380000, 0x390000
    image, scratch = 0x200000, 0x300000
    lut_data = luts[0xacf8:0xacf8+13*4100]
    rng = random.Random(1291216)
    count = steps = loaded = loader_steps = 0
    for case, mode in enumerate(modes):
        setting, iso_index = divmod(case, len(iso))
        width, height, border = [(20, 18, 0), (34, 24, 1), (48, 24, 2)][case % 3]
        margin = border + 2
        raw = struct.unpack_from('<2050h', lut_data, 4100*iso_index)

        def modify(value):
            variants = (value >> 2, value >> 1, value, 2*value, 4*value, 3*(value >> 1), 3*value)
            return min(2048, max(-2048, variants[mode-1]))

        lut = tuple(map(modify, raw))
        data = [rng.randrange(16384) for _ in range(width*height)]
        expected = data.copy()
        weights = (-1, 1), (0, 2), (1, 1)
        for row in range(margin, height-margin):
            for col in range(margin, width-margin):
                center = data[row*width+col]
                blur = sum(data[(row+dy)*width+col+dx]*wy*wx
                           for dy, wy in weights for dx, wx in weights) >> 4
                residual = min(1024, max(-1024, center-blur))
                expected[row*width+col] = min(16383, max(0, center+lut[1024+residual]))

        dsp.reset()
        dsp.write(source, lut_data)
        dsp.words(config, mode, 0, 0, source, table, 0, len(raw))
        loader_steps += dsp.run(0xfeb11f10, config, iso_index)
        if struct.unpack('<2050h', dsp.read(table, 4100)) != lut:
            raise AssertionError(f'Sharp LUT transform or ISO addressing: {setting=} ISO={iso[iso_index]}')
        loaded += len(lut)
        dsp.write(image, struct.pack(f'<{len(data)}H', *data))
        dsp.words(border_addr, border)
        dsp.words(SP+12, scratch, config, border_addr)
        steps += dsp.run(0xffa03d90, width, height, image)
        if dsp.read(border_addr, 4) != struct.pack('<I', margin):
            raise AssertionError(f'Sharp wrapper border: {setting=} ISO={iso[iso_index]}')
        actual = list(struct.unpack(f'<{len(data)}H', dsp.read(image, len(data)*2)))
        if actual != expected:
            index = next(i for i, (got, want) in enumerate(zip(actual, expected)) if got != want)
            raise AssertionError(f'Sharp {setting=} ISO={iso[iso_index]} pixel={divmod(index, width)} '
                                 f'{actual[index]} != {expected[index]}')
        count += len(data)

    for bypass_mode in (0, 8):
        dsp.reset()
        lut_sentinel = bytes([0x5a])*4100
        image_sentinel = bytes([0x32])*(20*18*2)
        dsp.write(table, lut_sentinel)
        dsp.words(config, bypass_mode, 0, 0, source, table, 0, 2050)
        loader_steps += dsp.run(0xfeb11f10, config, 0)
        dsp.write(image, image_sentinel)
        dsp.words(border_addr, 1)
        dsp.words(SP+12, scratch, config, border_addr)
        steps += dsp.run(0xffa03d90, 20, 18, image)
        if (dsp.read(table, 4100) != lut_sentinel or
                dsp.read(image, len(image_sentinel)) != image_sentinel or
                dsp.read(border_addr, 4) != struct.pack('<I', 1)):
            raise AssertionError(f'Sharp bypass mode {bypass_mode} modified buffer or border')
    return {'cases':len(modes), 'bypass_cases':2, 'compared_lut_entries':loaded,
            'compared_samples':count, 'loader_instructions':loader_steps,
            'wrapper_and_kernel_instructions':steps}


def check_gain_normalization(dsp):
    rng = random.Random(1216)
    count = steps = 0
    examples = []
    for case in range(400):
        red, blue = (10000,16000) if case == 0 else (25000,16000) if case == 1 else (rng.randrange(6000,36000),rng.randrange(6000,36000))
        red_high,blue_high = (red,blue) if case<2 else (rng.randrange(6000,36000),rng.randrange(6000,36000))
        # First two cases isolate normalization with equal endpoints; the rest
        # also execute the signed two-point calibration interpolation.
        def truncdiv(n,d):
            return (abs(n)//abs(d)) * (-1 if (n<0)!=(d<0) else 1)
        ratios = []
        for lo,hi in [(red,red_high),(blue,blue_high)]:
            low,high = lo*8192//20000,hi*8192//20000
            slope = truncdiv((low-high)<<8,4000-8000)
            ratios.append(high + ((6000-8000)*slope >> 8))
        r,b = [min(65536,(1<<26)//x) for x in ratios]
        common = 16384 if r>16383 and b>16383 else (1<<28)//min(r,b)
        expected = [min(65536,r*common>>14),min(65536,common),min(65536,b*common>>14)]
        expected = [max(16384,x)&65535 for x in expected]
        dsp.reset()
        dsp.write(0x300000,struct.pack('<8H',red,blue,10000,10000,red_high,blue_high,10000,10000))
        dsp.write(0x400000,struct.pack('<5h',0,4000,8000,4000,8000))
        dsp.write(0x500010,struct.pack('<2h',6000,6000))
        dsp.words(SP+12,0x500000)
        steps += dsp.run(0xab588,0x200000,0x300000,0x400000)
        actual = list(struct.unpack('<3H',dsp.read(0x20000f,6)))
        if actual != expected:
            raise AssertionError(f'{case=} {red=} {blue=} normalized WB {actual} != {expected}')
        if case<2:
            examples.append({'raw_gain_q14':[r,16384,b],'common_q14':common,'request_q14':actual})
        count += 3
    return {'cases':400,'compared_gains':count,'executed_instructions':steps,'examples':examples}


def check_common_gain_on_bayer(dsp):
    """Exercise a white point for which the factory normalization changes exposure."""
    request_addr, calibration_addr, preset_addr = 0x200000, 0x300000, 0x400000
    scratch_addr, mosaic_addr, gain_addr = 0x500000, 0x600000, 0x700000
    width, height, margin, pedestal = 20, 18, 2, 44
    q14 = 16384
    # Equal calibration endpoints remove interpolation as a variable. The first
    # two vectors place the lowest gain on red and blue, the third on green.
    vectors = [(25000, 16000), (16000, 25000), (6000, 8000), (40000, 40000), (25000, 6000)]
    # Values on both sides of each prospective clipping point and under black.
    levels = [43, 44, 45, 1024, 4096, 6550, 6551, 6552, 8192, 12000, 16383]
    data = [levels[(x + 3*y) % len(levels)] for y in range(height) for x in range(width)]
    cases = []
    for red, blue in vectors:
        dsp.reset()
        request = bytearray(33)
        request[0x19] = 1
        request[0x1b] = 7  # Calibrated white point path through 0xAB588.
        dsp.write(request_addr, bytes(request))
        dsp.write(calibration_addr, struct.pack('<8H', *((red, blue, 10000, 10000)*2)))
        dsp.write(preset_addr, struct.pack('<5h', 0, 4000, 8000, 4000, 8000))
        # The outer routine copies the first 16 calibration bytes to scratch.
        # Its selected color temperatures are already in the following bytes.
        dsp.write(scratch_addr+0x10, struct.pack('<2h', 6000, 6000))
        dsp.words(SP+12, preset_addr, scratch_addr)
        steps = dsp.run(0xaba68, request_addr, calibration_addr, 0)
        unnormalized = (min(65536, (1<<26)//(red*8192//20000)), q14,
                        min(65536, (1<<26)//(blue*8192//20000)))
        common = (q14*q14)//min(unnormalized)
        scaled = tuple(min(65536, max(q14, gain*common >> 14)) for gain in unnormalized)
        expected = tuple(16384 if gain == 16385 else gain & 65535 for gain in scaled)
        actual = struct.unpack('<3H', dsp.read(request_addr+0xf, 6))
        if actual != expected:
            raise AssertionError(f'Calibrated WB request: {red=} {blue=} {actual} != {expected}')

        dsp.write(mosaic_addr, struct.pack(f'<{len(data)}H', *data))
        dsp.words(gain_addr, *actual)
        dsp.words(SP+12, gain_addr, margin, pedestal)
        steps += dsp.run(0xffa02e90, width, height, mosaic_addr)
        samples = struct.unpack(f'<{len(data)}H', dsp.read(mosaic_addr, len(data)*2))
        changed_samples = 0
        gained_clips = 0
        for y in range(margin, height-margin):
            for x in range(margin, width-margin):
                i = y*width + x
                channel = (0, 1, 1, 2)[(y%2)*2 + x%2]
                reference = pedestal + ((data[i]-pedestal)*unnormalized[channel] >> 14)
                normalized = pedestal + ((data[i]-pedestal)*actual[channel] >> 14)
                if samples[i] != min(16383, max(0, normalized)):
                    raise AssertionError(f'Normalized Bayer result at {(x,y)}: {actual=} {normalized=}')
                changed_samples += samples[i] != min(16383, max(0, reference))
                gained_clips += normalized > 16383 and reference <= 16383
        cases.append({'input_gain_q14':unnormalized, 'common_q14':common, 'packed_gain_q14':actual,
                      'overflowed_channels':scaled.count(65536), 'changed_vs_unnormalized':changed_samples,
                      'new_strict_highlight_overflows':gained_clips, 'executed_instructions':steps})
    if not cases[0]['new_strict_highlight_overflows'] or not cases[4]['overflowed_channels']:
        raise AssertionError('Synthetic white points did not exercise common gain and packing overflow')
    return cases

def check_chroma_bounds(dsp):
    green_plane, color_difference = 0x200000, 0x300000
    red_plane, blue_plane, border_addr = 0x400000, 0x500000, 0x600000
    steps = compared = bounded_black = bounded_white = cases = 0
    vectors = [(200, -600), (200, -200), (200, -199), (200, 300),
               (12000, -600), (12000, 4382), (12000, 4383), (12000, 4384), (12000, 6000)]
    for width, height, border in ((20, 18, 2), (34, 24, 4), (48, 28, 0)):
        margin = border + 1
        size = width*height
        active = (width-2*margin)*(height-2*margin)
        for green, difference in vectors:
            dsp.reset()
            dsp.write(green_plane, struct.pack('<H', green)*size)
            dsp.write(color_difference, struct.pack('<h', difference)*size)
            dsp.write(red_plane, struct.pack('<H', 0x5678)*size)
            dsp.write(blue_plane, struct.pack('<H', 0x7890)*size)
            dsp.words(border_addr, border)
            dsp.words(SP+12, blue_plane, width, height, border_addr)
            steps += dsp.run(0xffa03410, color_difference, green_plane, red_plane)
            value = min(16383, max(0, green+difference))
            for address, sentinel in ((red_plane, 0x5678), (blue_plane, 0x7890)):
                expected = [value if margin <= row < height-margin and margin <= col < width-margin
                            else sentinel for row in range(height) for col in range(width)]
                if dsp.read(address, 2*size) != struct.pack(f'<{size}H', *expected):
                    raise AssertionError(f'Chroma bounds/border: {width=} {height=} {border=} {green=} {difference=}')
            if dsp.read(border_addr, 4) != struct.pack('<I', margin):
                raise AssertionError('Chroma wrapper did not grow its border by one')
            bounded_black += 2*active if green+difference < 0 else 0
            bounded_white += 2*active if green+difference > 16383 else 0
            compared += 2*size
            cases += 1
    return {'cases':cases, 'compared_samples':compared, 'executed_instructions':steps,
            'strict_under_zero':bounded_black, 'strict_over_white':bounded_white,
            'scope':'Constant green and color-difference planes, exercising reconstruction bounds and borders.'}



def check_chroma_to_matrix(dsp, luts):
    """Compare the four CFA positions and measure the RGB effect of source clipping."""
    diff_addr, green_addr, red_addr, blue_addr = 0x200000, 0x300000, 0x400000, 0x500000
    border_addr, curve_addr, matrix_addr, output_addr = 0x600000, 0x610000, 0x620000, 0x630000
    rng = random.Random(163832047)
    matrix = struct.unpack_from('<18h', luts, 0xb44 + 2*36)
    curve = luts[0xcf8+2*2048:0xcf8+3*2048]
    width, height, border, pedestal = 28, 24, 2, 44
    margin = border + 1
    size = width*height
    coords = [(x, y) for y in range(margin, height-margin) for x in range(margin, width-margin)]
    changed, overflows, steps, compared = 0, 0, 0, 0
    for seq in range(10):
        # Distinct values at every phase verify argument order as well as weights.
        # Signed color differences and bright green include strict light and dark clipping.
        green = [rng.randrange(16384) for _ in range(size)]
        difference = [rng.randrange(-12000, 12001) for _ in range(size)]
        unclipped = []
        for x, y in coords:
            i = y*width+x
            rgb = [0, green[i], 0]
            for c, phase in [(0, 0), (2, 1)]:
                horizontal, vertical = (x & 1) != phase, (y & 1) != phase
                if horizontal and vertical:
                    top = (difference[i-width-1] + difference[i-width+1]) >> 1
                    bottom = (difference[i+width-1] + difference[i+width+1]) >> 1
                    delta = (top + bottom) >> 1
                elif horizontal or vertical:
                    step = 1 if horizontal else width
                    delta = (difference[i-step] + difference[i+step]) >> 1
                else:
                    delta = difference[i]
                rgb[c] = green[i] + delta
            unclipped.append(rgb)
        dsp.reset()
        dsp.write(diff_addr, struct.pack(f'<{size}h', *difference))
        dsp.write(green_addr, struct.pack(f'<{size}H', *green))
        dsp.words(border_addr, border)
        dsp.words(SP+12, blue_addr, width, height, border_addr)
        steps += dsp.run(0xffa03410, diff_addr, green_addr, red_addr)
        rgb = []
        red = struct.unpack(f'<{size}H', dsp.read(red_addr, size*2))
        blue = struct.unpack(f'<{size}H', dsp.read(blue_addr, size*2))
        for (x, y), ref in zip(coords, unclipped):
            i = y*width+x
            pixel = (red[i], green[i], blue[i])
            expected = tuple(min(16383, max(0, v)) for v in ref)
            if pixel != expected:
                raise AssertionError(f'Chroma kernel at {seq=} {x=} {y=}: {pixel} != {expected}')
            overflows += sum(v > 16383 for v in ref)
            rgb.append(pixel)
        compared += 2*len(rgb)

        dsp.write(curve_addr, curve)
        dsp.write(matrix_addr, struct.pack('<18h', *matrix))
        rendered = []
        for pixels in (rgb, unclipped):
            # Suppress underflow in both cases. Only the 14-bit upper bound differs.
            for c, addr in enumerate([red_addr, green_addr, blue_addr]):
                dsp.write(addr, struct.pack(f'<{len(pixels)}H', *(max(0, v[c]) for v in pixels)))
            dsp.words(SP+12, 0, 0, pedestal, curve_addr, red_addr, green_addr, blue_addr, output_addr, matrix_addr)
            steps += dsp.run(0xffa00f00, 0, 0, len(rgb)-1)
            rendered.append(dsp.read(output_addr, len(rgb)*3))
        changed += sum(a != b for a, b in zip(*rendered))
    if not changed:
        raise AssertionError('Expected source clipping to change the encoded result')
    return {'cases':10, 'reconstructed_channels':compared, 'strict_highlight_overflows':overflows,
            'matrix_output_channels_changed_by_source_clipping':changed, 'executed_instructions':steps}


def check_matrix_highlights(dsp, luts):
    rng = random.Random(204716383)
    count = steps = clipped_low = clipped_high = 0
    for saturation in range(5):
        matrix = struct.unpack_from('<18h',luts,0xb44+36*saturation)
        for contrast in range(5):
            curve = luts[0xcf8+2048*contrast:0xcf8+2048*(contrast+1)]
            for pedestal in [0,44,624]:
                data = [[rng.randrange(16384) for _ in range(3)] for _ in range(200)]
                data[:4] = [[0,0,0],[16383,16383,16383],[16383,0,0],[0,16383,0]]
                expected = []
                for rgb in data:
                    q = [max(0,v-pedestal) for v in rgb]
                    branch = 0 if q[0]>=q[1] else 9
                    for row in range(3):
                        index = sum(matrix[branch+row*3+c]*q[c] for c in range(3)) >> 16
                        clipped_low += index<0
                        clipped_high += index>2047
                        expected.append(curve[min(2047,max(0,index))])
                dsp.reset()
                for c,addr in enumerate([0x200000,0x300000,0x400000]):
                    dsp.write(addr,struct.pack('<200H',*(v[c] for v in data)))
                dsp.write(0x500000,curve)
                dsp.write(0x700000,struct.pack('<18h',*matrix))
                dsp.words(SP+12,0,0,pedestal,0x500000,0x200000,0x300000,0x400000,0x600000,0x700000)
                steps += dsp.run(0xffa00f00,0,0,len(data)-1)
                actual = list(dsp.read(0x600000,len(data)*3))
                if actual != expected:
                    i = next(i for i,(a,b) in enumerate(zip(actual,expected)) if a!=b)
                    raise AssertionError(f'Matrix {saturation=} {contrast=} {pedestal=} channel={i} {actual[i]} != {expected[i]}')
                count += len(data)*3
    return {'cases':75,'compared_channels':count,'executed_instructions':steps,
            'negative_indices_clipped':clipped_low,'over_white_indices_clipped':clipped_high}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('firmware',type=Path)
    ap.add_argument('--sim-source',required=True,type=Path)
    ap.add_argument('--output',required=True,type=Path)
    ap.add_argument('--wb-dng', action='append', type=Path, default=[],
                    help='Check captured RAW patches using the DNG white point (requires rawpy and NumPy)')
    args = ap.parse_args()
    revision = subprocess.check_output(['git','-C',str(args.sim_source),'rev-parse','HEAD'],text=True).strip()
    if revision != SIM_COMMIT:
        raise ValueError('Unverified simulator revision')
    args.output.mkdir(parents=True,exist_ok=True)
    lib = args.output/'libm9-dsp-runner.dylib'
    subprocess.run(['cc','-O2','-std=gnu11','-dynamiclib','-I'+str(args.sim_source),
                    str(ROOT/'tools/m9-dsp-runner.c'),str(args.sim_source/'bfin-sim.c'),'-o',str(lib)],check=True)
    members = firmware_members(args.firmware)
    dsp = DSP(lib, boot_segments(members['BF561/bf0'])+[(0x20000,members['BF547'])])
    report = {'firmware_sha256':hashlib.sha256(args.firmware.read_bytes()).hexdigest(),
              'simulator_commit':revision,'bf547_vma':'0x20000',
              'white_balance':check_wb(dsp),'wb_request_pipeline':check_wb_request_pipeline(dsp),
              'iso_requests':check_iso_requests(dsp,members['LUTS/PROCESS/LUTS']),
              'sharpening':check_sharp(dsp,members['LUTS/PROCESS/LUTS']),
              'gain_normalization':check_gain_normalization(dsp),
              'common_gain_on_bayer':check_common_gain_on_bayer(dsp),
              'chroma_bounds':check_chroma_bounds(dsp),
              'chroma_to_matrix':check_chroma_to_matrix(dsp,members['LUTS/PROCESS/LUTS']),
              'matrix_highlights':check_matrix_highlights(dsp,members['LUTS/PROCESS/LUTS']),
              'scope':'Selected original functions in instruction simulator; not physical DSP or JPEG-engine validation.'}
    if args.wb_dng:
        report['dng_white_balance'] = [check_dng_wb(dsp, path) for path in args.wb_dng]
    (args.output/'results.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(report,indent=2))


if __name__ == '__main__':
    main()
