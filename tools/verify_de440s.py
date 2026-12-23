#!/usr/bin/env python3
"""Compare star-positioning's Kotlin ephemeris export against the local DE440s SPK.
Requires jplephem (`pip install jplephem`); reads no network.
"""
import csv, math, sys
from pathlib import Path
import numpy as np

ROOT = Path(__file__).resolve().parent.parent
KERNEL = ROOT / "ephemeris/de440s/de440s.bsp"
CSV = ROOT / "docs/diagnostics/zenith-20261222/ephemeris_kotlin.csv"

def precession(jd):
    t=(jd-2451545.0)/36525.0; arc=math.pi/(180*3600)
    zeta=(2.650545+2306.083227*t+0.2988499*t*t+0.01801828*t**3)*arc
    z=(-2.650545+2306.077181*t+1.0927348*t*t+0.01826837*t**3)*arc
    th=(2004.191903*t-0.4294934*t*t-0.04182264*t**3)*arc
    def rx(a):
        c=math.cos(a); s=math.sin(a); return np.array([[1,0,0],[0,c,s],[0,-s,c]])
    def ry(a):
        c=math.cos(a); s=math.sin(a); return np.array([[c,0,-s],[0,1,0],[s,0,c]])
    def rz(a):
        c=math.cos(a); s=math.sin(a); return np.array([[c,s,0],[-s,c,0],[0,0,1]])
    return rz(-zeta) @ ry(th) @ rz(-z)

def main():
    from jplephem.spk import SPK
    k = SPK.open(str(KERNEL)); seg = {(s.center,s.target): s for s in k.segments}
    def pos(c,t,jd): return seg[(c,t)].compute(jd)
    def body_vec(body,jd):
        earth = pos(0,3,jd) + pos(3,399,jd)
        if body=='SUN': return pos(0,10,jd)-earth
        if body=='MOON': return pos(3,301,jd)
        if body=='MERCURY': return pos(0,1,jd)+pos(1,199,jd)-earth
        if body=='VENUS': return pos(0,2,jd)+pos(2,299,jd)-earth
        return pos(0,{'MARS':4,'JUPITER':5,'SATURN':6,'URANUS':7,'NEPTUNE':8}[body],jd)-earth
    by={}
    for r in csv.DictReader(CSV.open(encoding='utf-8')):
        ms=int(r['utcMillis']); jd=2440587.5+ms/86400000.0+69.184/86400.0
        v=body_vec(r['body'],jd)
        kra,kdec=float(r['raDeg']),float(r['decDeg'])
        u1=np.array([math.cos(math.radians(kdec))*math.cos(math.radians(kra)),
                     math.cos(math.radians(kdec))*math.sin(math.radians(kra)), math.sin(math.radians(kdec))])
        for label,P in [('ICRF',np.eye(3)),('TOD',precession(jd))]:
            vv=P@v; dist=np.linalg.norm(vv)
            ra=math.degrees(math.atan2(vv[1],vv[0]))%360; dec=math.degrees(math.asin(vv[2]/dist))
            u2=np.array([math.cos(math.radians(dec))*math.cos(math.radians(ra)),
                         math.cos(math.radians(dec))*math.sin(math.radians(ra)), math.sin(math.radians(dec))])
            sep=math.degrees(math.acos(np.clip(np.dot(u1,u2),-1,1)))*3600
            by.setdefault((r['body'],label),[]).append(sep)
    for body in ['SUN','MOON','MERCURY','VENUS','MARS','JUPITER','SATURN']:
        for label in ['ICRF','TOD']:
            a=by.get((body,label),[])
            if a: print(f"{body:8s} {label:4s} n={len(a):2d} median={np.median(a):8.1f}\" max={max(a):8.1f}\"")
    k.close()

if __name__=='__main__':
    main()
