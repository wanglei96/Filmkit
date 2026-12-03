#!/usr/bin/env python3
"""Generate independent scalar DSP oracle vectors for M9FirmwareTest.cpp.

The frame bridges are independently computed by the research Python reference
(Robertson/Bradford/CM, PhotonCamera 721d6c7c) and frozen in m9-bridges.json.
No native sampling/rendering code is used to generate expected byte values.
"""
import argparse
import json
import math
from pathlib import Path
import random
import struct

ROOT = Path(__file__).resolve().parents[1]

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('output', type=Path)
    ap.add_argument('--profile', type=Path, default=ROOT/'app/src/test/resources/digital/m9-firmware.fkd')
    args = ap.parse_args()
    blob = args.profile.read_bytes()
    assert len(blob)==2148 and struct.unpack_from('<4I',blob)==(0x314d4b46,1,2,0)
    matrices=struct.unpack_from('<18h',blob,24);curve=blob[100:]
    bridges=json.loads((ROOT/'app/src/test/resources/digital/m9-bridges.json').read_text())['whites']
    rng=random.Random(20261202)
    edges=[[0,0,0],[1,1,1],[.2,.2,.3],[-.1,.5,1.3],[.1,.1+1e-8,.7],[.9,.9,.9],[.5,.50001,.1]]
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with args.output.open('wb') as fp:
        for i in range(10000):
            scene=edges[i] if i<len(edges) else [rng.uniform(-.3,1.4) for _ in range(3)]
            matrix=sum(bridges[i%len(bridges)]['Rec2020_to_M9'],[])
            ev=((i%9)-4)/2
            q=[math.floor(min(1,max(0,sum(matrix[r*3+c]*scene[c] for c in range(3))*2**ev))*16383) for r in range(3)]
            branch=0 if q[0]>=q[1] else 9
            expected=[curve[min(2047,max(0,sum(matrices[branch+3*r+c]*q[c] for c in range(3))>>16))]/255 for r in range(3)]
            fp.write(struct.pack('<16d',ev,*matrix,*scene,*expected))
    print('Generated 10000 independent scalar firmware vectors:',args.output)

if __name__=='__main__': main()
