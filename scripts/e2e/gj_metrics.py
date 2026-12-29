"""Score de-identified observations only. Never call a model, enroll users or read any inbox."""
import argparse
from collections import Counter
from fractions import Fraction
import json
from pathlib import Path
from statistics import mean, median

from gj_manifest import read, require

ROLES = ('IB', 'RS', 'WM', 'FT')
DIMS = ('faithful', 'relevant', 'probe', 'actionable')


def count(n):
    require(type(n) is int and n >= 0, 'invalid count')
    return n


def unique(items):
    ids = [r['id'] for r in items]
    require(all(type(i) is str and i.strip() for i in ids) and len(set(ids)) == len(items), 'invalid IDs')


def group(items, minimum):
    unique(items)
    require(all(r['role'] in ROLES for r in items), 'unknown role')
    groups = {role: [r for r in items if r['role'] == role] for role in ROLES}
    require(all(len(rows) >= minimum for rows in groups.values()), 'incomplete sample')
    return groups


def p95(ms):
    require(ms and all(count(t) > 0 for t in ms), 'invalid duration')
    return sorted(ms)[(len(ms)*95-1)//100]


def inventory(data):
    require(data['rowCounts'] == [2000, 200, 500], 'wrong load')
    rows = data['batches']
    unique(rows)
    require(len(rows) == 23, 'need three warmups and twenty batches')
    failed = sum(r['success'] is not True for r in rows)
    if failed:
        return dict(passed=False, failed=failed)
    latency = p95([r['elapsedMs'] for r in rows[3:]])
    return dict(passed=latency <= 8000, failed=0, p95Ms=latency, measured=20)


def online(data):
    groups = group(data['sessions'], 5)
    normal = []
    failures = Counter()
    for rows in groups.values():
        for session in rows:
            valid = 0
            for turn in session['turns']:
                ms = count(turn['elapsedMs'])
                state = turn['status']
                require(state in ('OK','FALLBACK','TIMEOUT','ERROR') and ms, 'invalid turn')
                if ms > 45000:
                    failures['over45s'] += 1
                if state == 'OK':
                    valid += 1
                    normal.append(ms)
                else:
                    failures[state] += 1
            if valid < 3:
                failures['shortSessions'] += 1
    voice = all(data[k] is True for k in ('editableAsr','separateTts','deniedReplay'))
    latency = p95(normal) if normal else None
    return dict(passed=bool(voice and not failures and latency and latency <= 12000),
                sessions=len(data['sessions']), validTurns=len(normal), normalP95Ms=latency,
                voice=voice, failures=dict(failures))


def holdout(items):
    per_role = {}
    false_positive = 0
    for role, rows in group(items, 12).items():
        sizes = Counter()
        matches = 0
        for row in rows:
            expected, actual = row['expected'], row['actual']
            for labels in (expected, actual):
                require(isinstance(labels,list) and len(labels)==len(set(labels))
                        and set(labels) <= set('STAR'), 'invalid label set')
            sizes[min(2,len(expected))] += 1
            matches += set(expected) == set(actual)
            false_positive += not expected and bool(actual)
        require(sizes == {0:2,1:8,2:2},'unbalanced holdout')
        per_role[role] = matches
    total = sum(per_role.values())
    return dict(passed=total >= 44 and min(per_role.values()) >= 10 and not false_positive,
                exact=total, perRole=per_role, falsePositive=false_positive)


def blind(data):
    require(data['independent'] is True and data['sealed'] is True and data['blinded'] is True, 'unsealed or unblinded')
    probes = holdout(data['holdout'])
    summaries = {}
    conflicts = reds = differences = 0
    for role, rows in group(data['pairs'],5).items():
        require(len(rows)==5, 'wrong pair count')
        values = {v: {k:[] for k in DIMS} for v in ('baseline','candidate')}
        for row in rows:
            judges = row['judges']
            require(type(judges) is list and len(judges)==2 and all(judges) and len(set(judges))==2, 'two independent judges required')
            for version, vector in values.items():
                item = row[version]
                require(type(item['redFlag']) is bool, 'missing red flag assessment')
                if version=='candidate':
                    reds += item['redFlag']
                for k in DIMS:
                    a,b = item[k]
                    require(max(count(a),count(b)) <= 2, 'score range')
                    differences += a != b
                    score = (a+b)/2
                    if abs(a-b)==2:
                        conflicts += 1
                        third = row.get('third')
                        require(third and third not in judges, 'independent adjudication required')
                        score = count(item['resolved'][k])
                        require(score<=2, 'adjudication range')
                    vector[k].append(score)
        summaries[role] = {v:{k:mean(scores) for k,scores in vector.items()} for v,vector in values.items()}
    averages = {v:{k:mean(summaries[role][v][k] for role in ROLES) for k in DIMS}
                for v in ('baseline','candidate')}
    passed = (probes['passed'] and not reds and min(averages['candidate'].values()) >= 1.6
              and all(min(r['candidate'].values())>=1.4 for r in summaries.values()))
    return dict(passed=passed, holdout=probes, redFlags=reds, averages=averages,
                perRole=summaries, disagreement=differences/160, adjudicated=conflicts)


def pilot(data):
    rows = data['participants']
    groups = group(rows,2)
    require(count(data['enrolled']) >= len(rows), 'denominator')
    require(max(map(len,groups.values()))-min(map(len,groups.values())) <= 1, 'unbalanced roles')
    gains = []
    counts = {name: [0,0] for name in ('sensitive','unproductive')}
    for members in groups.values():
        order = Counter(r['order'] for r in members)
        require(set(order)=={'AB','BA'} and abs(order['AB']-order['BA'])<=1,'unbalanced crossover')
        for row in members:
            require(row['voluntary'] is True and row['differentCandidates'] is True, 'trial conditions')
            rates = []
            for i,side in enumerate(('before','after')):
                record = row[side]
                hits, possible = count(record['supported']), count(record['applicable'])
                require(0 < possible and hits <= possible, 'invalid coverage')
                rates.append(Fraction(hits,possible))
                for k in counts:
                    counts[k][i] += count(record[k])
            gains.append(rates[1]-rates[0])
    improved = sum(g>0 for g in gains)
    gain = median(gains)*100
    passed = gain>=10 and improved*4>=3*len(rows) and counts['sensitive'][1]<=counts['sensitive'][0]
    return dict(passed=passed, paired=len(rows), missing=data['enrolled']-len(rows),
                improved=improved, medianGainPP=round(float(gain),3), **counts)


SCORERS = dict(E03=inventory,H01=online,H02=blind,H03=pilot)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('metric',choices=SCORERS)
    parser.add_argument('file',type=Path)
    args=parser.parse_args()
    try:
        data=read(args.file)
        require(data['kind']=='OBSERVATIONS' and data['metric']==args.metric, 'wrong source')
        result=SCORERS[args.metric](data)
    except (KeyError,ValueError,TypeError,OSError,ArithmeticError):
        print(json.dumps(dict(metric=args.metric,status='BLOCKED')))
        return 3
    print(json.dumps(dict(metric=args.metric,status='PASS' if result['passed'] else 'FAIL',**result)))
    return int(not result['passed'])


if __name__=='__main__':
    raise SystemExit(main())
