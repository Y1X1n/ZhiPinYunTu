"""Check the offline+UI acceptance manifest only. No network, services or writes."""
from pathlib import Path
from datetime import datetime
from decimal import Decimal, ROUND_HALF_UP
import hashlib
import json
import re

ROOT = Path(__file__).resolve().parent
STAGES = "preflight bootstrap g1 g3 fixture off1 off2 off3 flow ui".split()
DIMS = set("COVERAGE STAR_PROBE QUESTION_QUALITY ANCHOR_FEEDBACK ATTRACTION_COMPLIANCE".split())


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def obj(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "JSON duplicate key")
        result[key] = value
    return result


def read(path):
    return json.loads(path.read_text(encoding="utf8"), object_pairs_hook=obj,
                      parse_constant=lambda _: require(False, "nonfinite number"))


def positive(x):
    return type(x) is int and x > 0


def stamp(s):
    val = datetime.fromisoformat(s.replace('Z', '+00:00'))
    require(val.tzinfo is not None, "missing time zone")
    return val


def check_manifest(data, folder=None):
    """Example mode checks relationships only. Actual runs must include the files."""
    expect_kind = 'RUN' if folder is not None else 'EXAMPLE'
    require(data['kind'] == expect_kind and data['schemaVersion'] == 1, "kind/version")
    require(data['scope'] == 'FULL' and data['profile'] == 'offline', "offline full run only")
    require(type(data['externalModelCalls']) is int and data['externalModelCalls'] == 0, "external calls")
    require(all(isinstance(data[k], str) and data[k].strip()
                for k in ('runId', 'environment', 'fixtureVersion')), "run metadata")
    require(type(data['seed']) is int, "missing seed")
    require(re.fullmatch('[0-9a-f]{40}', data['sourceCommit'])
            and data['sourceCommit'] == data['buildCommit'], "commit mismatch")
    start, end = stamp(data['startedAt']), stamp(data['finishedAt'])
    require(data['runId'] == data['environment'] and data.get('status') == 'PASS', "wrong environment or status")
    require(start < end, "time order")
    require([s['name'] for s in data['stages']] == STAGES, "missing or unordered stage")
    required = read(ROOT / 'gj_required.json')['offline']
    require(list(required) == STAGES and data['globalErrors'] == [], 'case catalog/global errors')
    for step in data['stages']:
        name = step['name']
        require(step['status'] == 'PASS' and positive(step['passed'])
                and step['failed'] == 0 and positive(step['elapsedMs'])
                and step.get('executionErrors', 0)==0 and step.get('failedSections', 0)==0,
                name + ' status/count')
        cases = step['cases']
        require(type(step['exitCode']) is int and step['exitCode'] == 0, name + ' exit code')
        require([case['id'] for case in cases] == required[name], name + ' missing/repeated case')
        require(all(case['status']=='PASS' and positive(case['assertions']) for case in cases)
                and sum(case['assertions'] for case in cases) == step['passed'], name + ' case results')
        require(step['evidence'] == f'evidence/{name}.json'
                and re.fullmatch('[0-9a-f]{64}', step['sha256']), name + ' evidence')
        if folder is not None:
            path = (folder / step['evidence']).resolve()
            require(folder.resolve() in path.parents and path.is_file(), name + ' file')
            require(hashlib.sha256(path.read_bytes()).hexdigest() == step['sha256'], name + ' digest')
            facts = read(path)
            require(facts['runId'] == data['runId'] and facts['name'] == name, name + ' wrong run')
            for counter in ('executionErrors','failedSections'):
                require(facts.get(counter)==step.get(counter), name + ' counters')
            require(all(facts[k] == step[k] for k in ('passed', 'failed', 'status', 'exitCode', 'cases')), name + ' counts')

    ids = data['objects']
    require(all(positive(ids[k]) for k in (
        'companyId batchId revision sessionId employeeId evalId wishId planId confirmedRevision '
        'insufficientEmployeeId insufficientPlanId').split()), "missing object ID")

    def same(row, keys):
        require(all(type(row[k]) is int and row[k] == ids[k] for k in keys.split()), "wrong object")

    coach = data['coach']
    same(coach, 'sessionId')
    require(positive(coach['ruleConfigId']) and coach['model'] == 'OFFLINE_RULE_ENGINE', "coach mode")
    require(set(coach['weights']) == DIMS == set(coach['adjusted']), "scoring dimension set")
    total = points = Decimal(0)
    for dim in sorted(DIMS):
        w, a = (Decimal(str(coach[k][dim])) for k in ('weights', 'adjusted'))
        require(0 <= w <= 100 and 0 <= a <= 100, "score range")
        total += w
        points += w*a
    require(total > 0 and (points/total).quantize(Decimal('0.1'), rounding=ROUND_HALF_UP)
            == Decimal(str(coach['overallScore'])), "score mismatch")

    app = data['approval']
    same(app, 'companyId batchId revision')
    require(app['status'] == 'APPROVED' and app['approveCount'] == 1
            and positive(app['submittedBy']) and positive(app['approvedBy'])
            and app['submittedBy'] != app['approvedBy'], "approval pair")
    require(re.fullmatch('[0-9a-f]{64}', app['submitSnapshotHash'])
            and app['submitSnapshotHash'] == app['approvedSnapshotHash'], "snapshot mismatch")
    ev = data['evaluation']
    same(ev, 'companyId batchId employeeId evalId')
    require(ev['batchRevision'] == ids['revision'], "evaluation revision")
    plan = data['plan']
    same(plan, 'planId employeeId wishId confirmedRevision')
    require(plan['status'] in ('CONFIRMED', 'COMMUNICATED') and plan['generationStatus'] == 'DONE'
            and plan['level'] in ('PARTIAL', 'SUFFICIENT'), "plan state")
    for key in ('allowed', 'frozen', 'aiRefs', 'currentRefs'):
        require(isinstance(plan[key], list) and plan[key]
                and all(isinstance(k, str) and k.strip() for k in plan[key]), key)
    common = set(plan['allowed']) & set(plan['frozen'])
    require({f"EVAL:{ids['evalId']}", f"WISH:{ids['wishId']}"} <= common
            and (set(plan['aiRefs']) | set(plan['currentRefs'])) <= common, "unfrozen reference")
    secondary = data['insufficient']
    require(ids['employeeId'] != ids['insufficientEmployeeId']
            and ids['planId'] != ids['insufficientPlanId']
            and secondary['employeeId'] == ids['insufficientEmployeeId']
            and secondary['planId'] == ids['insufficientPlanId']
            and secondary['status'] == 'NEED_MORE_EVIDENCE'
            and secondary['actionCount'] == 0, "insufficient branch")
    for action, target, id_key in (('INV_APPROVED', 'INVENTORY_BATCH', 'batchId'),
                                   ('DEV_PLAN_CONFIRM', 'DEV_PLAN', 'planId')):
        events = [e for e in data['audit'] if e['companyId'] == ids['companyId']
                  and e['targetType'] == target and e['targetId'] == ids[id_key]
                  and e['action'] == action and start <= stamp(e['timestamp']) <= end]
        require(len(events) == 1 and positive(events[0]['operatorId']), "missing/duplicate target audit")
        if action == 'INV_APPROVED':
            require(events[0]['operatorId'] == app['approvedBy'], "audit actor")
