"""Shared helpers for an isolated, synthetic Guojin run. No service access on import."""
import json
import os
import subprocess
import tempfile
from pathlib import Path


class Blocked(RuntimeError):
    """An environmental prerequisite is unavailable."""


def run_stage(main, *stages):
    # Reject a missing run before reading any old demo context or performing writes.
    if (os.getenv("GJ_STAGE") not in stages or not os.getenv("GJ_PRIVATE")
            or not os.getenv("GJ_POSTGRES") or os.getenv("GJ_PROFILE") not in {"offline", "online"}):
        print("BLOCKED: run via run_all_gj_e2e.py --fixture ... --out ... --only " + stages[0])
        return 3
    return run_checked(main)


def run_checked(main):
    try:
        return main()
    except Blocked:
        return 3


def required(profile):
    return json.loads(Path(__file__).with_name("gj_required.json").read_text(encoding="utf8"))[profile]


def save(path, data):
    path = Path(path)
    with tempfile.NamedTemporaryFile(mode='w', encoding='utf8', dir=path.parent, delete=False) as f:
        json.dump(data,f,ensure_ascii=False,indent=2,allow_nan=False)
    os.replace(f.name,path)


def private(name):
    return Path(os.environ['GJ_PRIVATE']) / name


def ids():
    path = private('ids.json')
    return json.loads(path.read_text()) if path.exists() else {}


def record_ids(**values):
    if not os.environ.get('GJ_PRIVATE'):
        return
    known = ids()
    for key,value in values.items():
        if type(value) is not int or value <= 0 or known.get(key,value) != value:
            raise ValueError("missing or changed object: "+key)
    save(private('ids.json'),{**known,**values})


def psql(sql,db="zpy"):
    if not os.environ.get('GJ_PRIVATE') or not os.environ.get('GJ_POSTGRES'):
        raise Blocked("isolated PostgreSQL required")
    return subprocess.run(['docker','exec',os.environ['GJ_POSTGRES'],'psql','-X','-v','ON_ERROR_STOP=1',
                           '-U','zpy','-d',db,'-t','-A','-c',sql],
                          capture_output=True,text=True,timeout=30)


def scalar(sql):
    q = psql("BEGIN READ ONLY; "+sql.rstrip(';')+"; ROLLBACK")
    if q.returncode:
        raise Blocked("isolated PostgreSQL query failed")
    return '\n'.join(line for line in q.stdout.splitlines() if line not in ('BEGIN','ROLLBACK')).strip()


def validate_stage(cases, expected):
    return (bool(expected) and isinstance(cases,list)
            and all(isinstance(c,dict) and c.get('status')=='PASS'
                    and type(c.get('assertions')) is int and c['assertions']>0 for c in cases)
            and [c.get('id') for c in cases]==expected)


class Counter:
    def __init__(self):
        self.passed = 0
        self.failed = []
        self.cases = []
        self.current = ""
        self.locations = []

    def checkpoint(self):
        # Persist positions and counts together. A timeout may kill the child without a finally block.
        if os.getenv('GJ_PRIVATE'):
            active = self.cases[:-1] + [dict(self.cases[-1], status='FAIL')]
            save(private('progress.json'), dict(cases=active, failures=self.locations))

    def section(self,name):
        self.current = name
        self.cases.append(dict(id=name.split()[0],assertions=0,status='PASS'))
        self.checkpoint()
        print(f"\n=== {name} ===",flush=True)

    def check(self,cond,msg,detail=None):
        if not self.cases:
            self.section("UNSCOPED")
        self.cases[-1]["assertions"] += 1
        if cond:
            self.passed += 1
        else:
            self.cases[-1]["status"] = "FAIL"
            self.failed.append(msg)
            # Only positional diagnostics. Never persist message bodies or request data.
            import sys
            self.locations.append((len(self.cases), self.cases[-1]["assertions"], sys._getframe(1).f_lineno))
            if os.getenv('GJ_PRIVATE'):
                save(private('failures.json'), self.locations)
            print("FAIL:",self.current.split()[0],msg if not os.getenv("GJ_PRIVATE") else len(self.failed))
        self.checkpoint()

    def summary(self,script_name):
        stage = os.getenv('GJ_STAGE')
        expected = (required(os.environ['GJ_PROFILE'])[stage] if stage else
                    [c['id'] for c in self.cases])
        ok = not self.failed and validate_stage(self.cases,expected)
        if stage:
            save(private('cases.json'),self.cases)
            save(private('summary.json'),True)
        print(f"[{script_name}] {self.passed} passed, {len(self.failed)} failed, complete={ok}")
        return 0 if ok else 1
