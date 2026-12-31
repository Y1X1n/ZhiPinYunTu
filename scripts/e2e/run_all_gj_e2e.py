#!/usr/bin/env python3
"""Plan or run the Guojin suite. Real execution needs an attested disposable stack."""
import argparse
from datetime import datetime, timezone
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

from gj_manifest import check_manifest, read
from gj_run import Blocked, required, save, validate_stage

HERE = Path(__file__).resolve().parent
SCRIPTS = dict(bootstrap="bootstrap_guojin_demo",g1="e2e_talent_g1_base",
               g2="e2e_talent_g2_coach",g3="e2e_talent_g3_inventory",g4="e2e_talent_g4_dev",
               fixture="gj_fixture",flow="e2e_talent_flow")


def resolve(profile,only,with_ui):
    stages = list(required(profile))
    if only is None or only.strip() == "all":
        return stages if with_ui else stages[:-1]
    selected = {s.strip() for s in only.split(',')}
    if not selected or not selected.issubset(stages):
        raise ValueError("unknown, empty or mixed stages")
    if with_ui:
        selected.add("ui")
    # All profiles use a linear dependency chain, including fixture creation.
    return stages[:1+max(stages.index(s) for s in selected)]


def drive(steps,stage):
    if not steps:
        return 2
    for key in steps:
        code = stage(key)
        if code:
            return code
    return 0


def now():
    return datetime.now(timezone.utc).isoformat()


def check_fixture(f,profile,ui):
    if not isinstance(f,dict) or f.get('isolated') is not True or f.get('synthetic') is not True:
        raise Blocked('requires a disposable synthetic fixture')
    name = f['environment']
    if not re.fullmatch(r'gjtest-[0-9a-f]{12,32}',name) or f['profile']!=profile:
        raise Blocked("environment mismatch")
    if (not re.fullmatch('[a-f0-9]{40}',f['buildCommit']) or not f['fixtureVersion']
            or type(f['seed']) is not int or f.get('fresh') is not True):
        raise Blocked("missing build or fixture")
    if profile=='online' and not (type(f['maxCost']) in (int,float) and 0 < f['maxCost'] < float('inf') and f.get('allowOnline') is True and f.get('allowSpeech') is True
                                  and f.get('budgetEnforced') is True):
        raise Blocked("online access, speech and enforced budget required")
    if profile=='offline' and f.get("egressDenied") is not True:
        raise Blocked('offline egress must be disabled')
    ports = [f[k+'Port'] for k in (['gateway','ai','hr','admin'] if ui else ['gateway','ai'])]
    if len(set(ports))!=len(ports) or not all(type(p) is int and 1024<=p<=65535 for p in ports):
        raise Blocked("bad endpoint binding")
    if not re.fullmatch(r'[A-Za-z0-9_-]{1,48}',f['secondEmployeeNo']):
        raise Blocked("invalid fixture employee")


def internal_host(project, container):
    network = project + '-isolated'
    internal = subprocess.check_output(
        ['docker','network','inspect','--format','{{.Internal}}',network],text=True,timeout=10).strip()
    links = json.loads(subprocess.check_output(
        ['docker','inspect','--format','{{json .NetworkSettings.Networks}}',container],text=True,timeout=10))
    if internal != 'true' or set(links) != {network}:
        raise Blocked('requires an isolated Docker network')
    addr = ipaddress.IPv4Address(links[network]['IPAddress'])
    if not addr.is_private or addr.is_loopback or addr.is_unspecified or addr.is_link_local:
        raise Blocked('invalid isolated address')
    return str(addr)


def preflight(f,ui):
    commit = subprocess.check_output(['git','rev-parse','HEAD'],cwd=HERE,text=True).strip()
    if commit!=f['buildCommit'] or subprocess.check_output(['git','status','--porcelain'],cwd=HERE):
        raise Blocked('build mismatch or dirty tree')
    # Inspect only test labels and readiness. Never dump container environments.
    project = f['environment']
    parts = ['postgres','redis','milvus','kafka','talent','gateway','ai']
    if ui:
        parts += ['hr','admin']
    for part in parts:
        name = project+'-'+part
        fmt = ('{{index .Config.Labels "com.docker.compose.project"}} '
               '{{index .Config.Labels "gj.test.commit"}} {{index .Config.Labels "gj.test.profile"}} '
               '{{.State.Health.Status}}')
        fields = subprocess.check_output(['docker','inspect','--format',fmt,name],text=True,
                                         stderr=subprocess.DEVNULL,timeout=15).split()
        if fields != [project,commit,f['profile'],'healthy']:
            raise Blocked("unverified dependency: "+part)
        if f.get('networkMode') == 'internal':
            internal_host(project,name)
        elif part in ('gateway','ai','hr','admin'):
            bindings = subprocess.check_output(['docker','port',name],text=True,timeout=10).splitlines()
            if not any(s.endswith(' -> 127.0.0.1:'+str(f[part+'Port'])) for s in bindings):
                raise Blocked("unverified port: "+part)
    # A renamed, previously used schema is not a fresh tenant. Test before bootstrap writes anything.
    check = '''SELECT
        (SELECT count(*) FROM talent_svc.flyway_schema_history WHERE success
            AND version IN ('1','2','3','4','5','6'))=6
        AND NOT EXISTS (SELECT FROM talent_svc.flyway_schema_history
            WHERE NOT success OR version::integer>6)
        AND NOT EXISTS (SELECT FROM talent_svc.talent_orgs)
        AND NOT EXISTS (SELECT FROM talent_svc.talent_employees)
        AND NOT EXISTS (SELECT FROM talent_svc.talent_coach_sessions)
        AND NOT EXISTS (SELECT FROM talent_svc.talent_inventory_batches)
        AND NOT EXISTS (SELECT FROM talent_svc.talent_dev_plans)'''
    db = subprocess.check_output(['docker','exec',project+'-postgres','psql','-X','-qAt','-v','ON_ERROR_STOP=1',
                                  '-U','zpy','-d','zpy','-c','BEGIN READ ONLY; '+check+'; ROLLBACK'],
                                 text=True,timeout=15,stderr=subprocess.DEVNULL)
    if db.strip()!='t':
        raise Blocked('migrations or empty talent fixture not verified')
    return commit


def safe_error(raw):
    # Persist source location and exception class only, never raw HTTP payloads or credentials.
    tail=(raw or b'')[-8192:].decode('utf8','replace')
    frames=re.findall(r'File "([^"]+)", line (\d+)',tail)
    kinds=re.findall(r'^([A-Za-z.]+(?:Error|Exception|Timeout|Blocked))[:\n]',tail,re.M)
    for path,line in reversed(frames):
        name=Path(path).name
        if name.endswith('.py') and name in {p.name for p in HERE.glob('*.py')}:
            return dict(file=name,line=int(line),kind=kinds[-1] if kinds else 'ChildError')
    return {}


def count_results(cases, failures):
    # FAIL also describes interrupted sections. Only a recorded check is a failed assertion.
    failed=len(failures)
    return max(0,sum(c['assertions'] for c in cases)-failed),failed


def execute(args,steps,fixture):
    run_id = fixture['environment']
    root = args.out / run_id
    root.mkdir(mode=0o700,parents=True,exist_ok=False)
    (root/'evidence').mkdir(mode=0o700)
    profile = args.profile
    expected = required(profile)
    manifest = dict(kind='RUN',schemaVersion=1,runId=run_id,profile=profile,
                    environment=run_id,seed=fixture['seed'],fixtureVersion=fixture['fixtureVersion'],
                    buildCommit=fixture['buildCommit'],startedAt=now(),globalErrors=[],
                    scope='FULL' if steps==list(expected) and getattr(args,'only',None) is None else 'PARTIAL',
                    requested=getattr(args,'only',None),resolved=steps,
                    stages=[dict(name=k,status='NOT_RUN') for k in steps])
    save(root/'run.json',manifest)
    with tempfile.TemporaryDirectory(dir=root) as d:
        private = Path(d)
        # Do not propagate ambient provider, service or proxy credentials to synthetic tests.
        allowed = ('PATH','LANG','LC_ALL','HOME','NODE_PATH','GJ_CHROMIUM','PLAYWRIGHT_BROWSERS_PATH',
                   'DOCKER_HOST','DOCKER_CONTEXT','DOCKER_CONFIG','XDG_RUNTIME_DIR')
        env = {**{k:os.environ[k] for k in allowed if k in os.environ},
               'GJ_PROFILE':profile,'GJ_STARTED':manifest['startedAt'],'GJ_PRIVATE':d,'TEMP':d,'TMP':d,'TMPDIR':d,
               'GJ_POSTGRES':run_id+'-postgres','GJ_SECOND_EMPLOYEE':fixture['secondEmployeeNo'],
               'PYTHONDONTWRITEBYTECODE':'1','NO_PROXY':'127.0.0.1,localhost'}
        for role in ('gateway','ai','hr','admin'):
            if role+'Port' in fixture:
                host = '127.0.0.1'
                if fixture.get('networkMode') == 'internal':
                    # Resolve only after the preflight verified ownership and an empty tenant.
                    continue
                env['GJ_'+role.upper()+'_URL']='http://'+host+':'+str(fixture[role+'Port'])

        def stage(key):
            row = manifest['stages'][steps.index(key)]
            t = time.monotonic()
            rc,cases,failures = 0,[],[]
            execution_error = False
            try:
                if key=='preflight':
                    manifest['sourceCommit']=preflight(fixture,'ui' in steps)
                    if fixture.get('networkMode') == 'internal':
                        for role in ('gateway','ai','hr','admin'):
                            if role+'Port' in fixture:
                                host=internal_host(run_id,run_id+'-'+role)
                                env['GJ_'+role.upper()+'_URL']='http://'+host+':'+str(fixture[role+'Port'])
                    if os.getenv('GJ_FIXTURE_INTERNAL'):
                        env['INTERNAL_TOKEN']=os.environ['GJ_FIXTURE_INTERNAL']
                    cases = [dict(id=i,status='PASS',assertions=1) for i in expected[key]]
                else:
                    env['GJ_STAGE']=key
                    save(private/'cases.json',[])
                    if key=='ui':
                        if getattr(args,'screenshots',False):
                            dest=root/'screens'
                            dest.mkdir(mode=0o700)
                            env['GJ_SCREENSHOTS']=str(dest.resolve())
                        cmd = ['node',str(HERE/'gj_ui.mjs')]
                    else:
                        cmd = [sys.executable,str(HERE/(SCRIPTS.get(key,'offline_mode_smoke')+'.py'))]
                    save(private/'failures.json',[])
                    save(private/'progress.json',{})
                    save(private/'summary.json',False)
                    save(private/'failure.json',{})
                    # Only emit schema-checked diagnostic data.
                    try:
                        proc = subprocess.run(cmd,env=env,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE,
                                              timeout=600,cwd=HERE)
                        rc = proc.returncode
                        stderr = getattr(proc,'stderr',None)
                    except subprocess.TimeoutExpired as ex:
                        rc,stderr,execution_error = 1,ex.stderr,True
                    progress = {}
                    if rc:
                        progress = read(private/'progress.json')
                        if not isinstance(progress,dict):
                            raise ValueError('bad stage progress')
                        diag=safe_error(stderr)
                        if diag:
                            row['error']=diag
                        ui_error=read(private/'failure.json')
                        if key=='ui' and isinstance(ui_error,dict) and re.fullmatch('[a-z0-9-]{1,50}',str(ui_error.get('step',''))):
                            row['uiStep']=ui_error['step']
                        # A failed check and an interrupted stage may both have occurred.
                        if key=='ui':
                            execution_error |= not isinstance(ui_error,dict) or ui_error.get('kind')!='AssertionError'
                        elif progress:
                            execution_error |= read(private/'summary.json') is not True
                        positions=progress.get('failures') if progress else read(private/'failures.json')
                        width = 2 if key=='ui' else 3
                        if not isinstance(positions,list) or not all(isinstance(f,list) and len(f)==width
                                and all(type(v) is int and v>0 for v in f) for f in positions):
                            raise ValueError('bad failure details')
                        failures=positions
                        if failures:
                            row['failedChecks']=failures
                    reported = read(private/'cases.json')
                    if execution_error and progress:
                        reported = progress.get('cases')
                    if not isinstance(reported,list) or not all(
                            isinstance(c,dict) and set(c)=={'id','assertions','status'}
                            and c['id'] in expected[key] and c['status'] in ('PASS','FAIL')
                            and type(c['assertions']) is int and c['assertions']>=0 for c in reported):
                        raise ValueError('malformed case summary')
                    cases = reported
                    if not rc and key=='flow':
                        proof = read(private/'proof.json')
                        if not isinstance(proof,dict) or set(proof) != {
                                'objects','coach','approval','evaluation','plan','insufficient','audit'}:
                            raise ValueError('malformed proof')
                        manifest.update(proof)
                if not validate_stage(cases,expected[key]) and not rc:
                    rc = 1
            except (Blocked,subprocess.SubprocessError,OSError,ValueError,KeyError,TypeError) as ex:
                execution_error = True
                rc = 3 if key=='preflight' or isinstance(ex,Blocked) else 1
                manifest['globalErrors'].append(key+':'+type(ex).__name__)
            if rc and not manifest['globalErrors']:
                manifest['globalErrors'].append(key+':incomplete')
            passed, failed = count_results(cases, failures)
            row.update(status={0:'PASS',3:'BLOCKED'}.get(rc,'FAIL'),exitCode=rc,cases=cases,
                       passed=passed, failed=failed,
                       failedSections=sum(c['status']=='FAIL' for c in cases),
                       executionErrors=int(execution_error or (rc != 0 and not failures)),
                       elapsedMs=max(1,int((time.monotonic()-t)*1000)))
            evidence = 'evidence/'+key+'.json'
            save(root/evidence,dict(row,runId=run_id))
            row.update(evidence=evidence,sha256=hashlib.sha256((root/evidence).read_bytes()).hexdigest())
            save(root/'run.json',manifest)
            print(key,row['status'],flush=True)
            return 3 if rc==3 else int(rc!=0)

        rc = drive(steps,stage)
        # A network mode flag alone is not a measurement. Never assume zero external calls.
        if not rc and profile=='offline' and 'flow' in steps:
            try:
                meter = json.loads(subprocess.check_output(
                    ['docker','exec',run_id+'-gateway','cat','/run/gj-test/model-calls.json'],
                    text=True,timeout=10,stderr=subprocess.DEVNULL))
                if (meter.get('environment')!=run_id or meter.get('commit')!=manifest['sourceCommit']
                        or type(meter.get('calls')) is not int or meter['calls']<0):
                    raise Blocked('missing metering')
                manifest['externalModelCalls']=meter['calls']
                if meter['calls']:
                    manifest['globalErrors'].append('externalModelCalls')
                    rc=1
            except (OSError,subprocess.SubprocessError,Blocked,ValueError,AttributeError):
                manifest['globalErrors'].append('meterUnavailable')
                rc=3
        manifest.update(finishedAt=now(),status={0:'PASS',3:'BLOCKED'}.get(rc,'FAIL'))
        if not rc and profile=='offline' and manifest['scope']=='FULL':
            try:
                check_manifest(manifest,root)
            except (OSError,ValueError,TypeError,KeyError,AttributeError,ArithmeticError) as ex:
                manifest['globalErrors'].append('evidence:'+type(ex).__name__)
                manifest['status']='FAIL'
                rc=1
        if not rc and manifest['scope']=='PARTIAL':
            manifest['status']='PARTIAL'
            print('PARTIAL: selected stages passed, full acceptance not established')
            if getattr(args,'require_full',False):
                rc=4
        save(root/'run.json',manifest)
        return rc


def main(argv=None):
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--profile',choices=['offline','online'],default='offline')
    p.add_argument('--only')
    p.add_argument('--with-ui',action='store_true')
    p.add_argument('--screenshots',action='store_true',help='save four synthetic UI views when UI is selected')
    p.add_argument('--require-full',action='store_true',help='exit 4 on successful PARTIAL runs')
    p.add_argument('--dry-run',action='store_true')
    p.add_argument('--fixture',type=Path)
    p.add_argument('--out',type=Path)
    args=p.parse_args(argv)
    try:
        steps=resolve(args.profile,args.only,args.with_ui)
    except ValueError as ex:
        print(str(ex))
        return 2
    if args.dry_run:
        print(json.dumps(dict(status='PLAN',profile=args.profile,requested=args.only,resolved=steps)))
        return 0
    try:
        if not args.fixture or not args.out:
            raise Blocked("provide --fixture and --out")
        fixture=read(args.fixture)
        check_fixture(fixture,args.profile,'ui' in steps)
        return execute(args,steps,fixture)
    except (Blocked,KeyError,OSError,TypeError,ValueError) as ex:
        print("BLOCKED",str(ex) if isinstance(ex,Blocked) else type(ex).__name__)
        return 3


if __name__=='__main__':
    sys.exit(main())
