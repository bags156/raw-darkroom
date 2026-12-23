"""places.py CITIES_DIR RG_CSV OUT.bin: packs the towns of the world for the app. Data: GeoNames, CC BY 4.0."""
import sys, json, csv, struct, collections, unicodedata, math
src, rg, out = sys.argv[1:4]
all_ = json.load(open(src + '/cities1000.json'))
countries = {c['iso']: c['name'] for c in json.load(open(src + '/countries.json')).values()}
near = {}
for r in csv.DictReader(open(rg, encoding='utf-8')):
    near[(r['cc'], r['name'])] = near.get((r['cc'], r['name']), []) + [(float(r['lat']), float(r['lon']), r['admin1'])]
votes = collections.defaultdict(collections.Counter)
for c in all_.values():
    for lat, lon, a in near.get((c['countrycode'], c['name']), []):
        if abs(lat - c['latitude']) < 0.02 and abs(lon - c['longitude']) < 0.02 and a:
            votes[(c['countrycode'], c['admin1code'])][a] += 1
state = {k: v.most_common(1)[0][0] for k, v in votes.items()}
state = {k: (v[8:] if v.startswith('State of ') else v) for k, v in state.items()}
C = [c for c in all_.values() if c['population'] >= (1000 if c['countrycode'] == 'US' else 5000)]
C.sort(key=lambda c: c['latitude'])
cc = sorted({c['countrycode'] for c in C})
st = sorted({(c['countrycode'], state.get((c['countrycode'], c['admin1code']), '')) for c in C})
ci = {k: i for i, k in enumerate(cc)}
si = {k: i for i, k in enumerate(st)}
f = open(out, 'wb')


def utf(s):
    b = s.encode()
    f.write(struct.pack('>H', len(b)) + b)


f.write(b'PLC1' + struct.pack('>iii', len(cc), len(st), len(C)))
for k in cc:
    utf(countries.get(k, k))
for k, n in st:
    f.write(struct.pack('>B', ci[k]))
    utf(n)
for c in C:
    s = si[(c['countrycode'], state.get((c['countrycode'], c['admin1code']), ''))]
    big = min(255, max(0, round(25 * math.log10(max(1, c['population'])))))
    f.write(struct.pack('>hhHB', round(c['latitude'] / 90 * 32767), round(c['longitude'] / 180 * 32767), s, big))
for c in C:
    utf(c['name'])
f.close()
import os
print(len(cc), len(st), len(C), os.path.getsize(out))
