"""Offline only: no sockets, containers or process launches."""
import json
import os
from types import SimpleNamespace
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from contextlib import redirect_stdout
from io import StringIO

import run_all_gj_e2e as run
from gj_run import Counter, required, validate_stage, save, record_ids, ids


class RunnerTests(unittest.TestCase):
    def test_no_effects(self):
        with patch.object(run, 'execute') as launch, redirect_stdout(StringIO()):
            for args in [['--only','oops'],['--only',''],['--only','all,g1'],['--only','g2'],
                         ['--profile','online','--only','off3'],['--only','g1,']]:
                self.assertEqual(run.main(args),2)
            self.assertEqual(run.main(['--only','ui','--dry-run']),0)
            self.assertEqual(run.main([]),3)
            launch.assert_not_called()

    def test_selection(self):
        self.assertEqual(run.resolve('offline','bootstrap,g1,g3,g1',False),
                         ['preflight','bootstrap','g1','g3'])
        self.assertEqual(run.resolve('offline','ui',False),list(required('offline')))
        self.assertNotIn('g2',run.resolve('offline',None,False))
        self.assertIn('off3',run.resolve('offline',None,False))
        self.assertIn('g2',run.resolve('online',None,False))
        self.assertNotIn('off3',run.resolve('online',None,False))
        self.assertNotIn('ui',run.resolve('offline',None,False))

    def test_fail_fast(self):
        for name in ['bootstrap','g1','fixture','off2']:
            calls = []
            def stage(key):
                calls.append(key)
                return int(name==key)
            names = list(required('offline'))
            self.assertEqual(run.drive(names,stage),1)
            self.assertEqual(calls,names[:names.index(name)+1])

    def test_empty_and_partial(self):
        with redirect_stdout(StringIO()):
            counter = Counter()
            self.assertEqual(counter.summary('empty'),1)
            counter.section('K01 one')
            counter.check(True,'ok')
            counter.section('K02 two')
            self.assertEqual(counter.summary('partial'),1)
        result = [{'id':'a','status':'PASS','assertions':1}]
        self.assertTrue(validate_stage(result,['a']))
        for cases in ([],result*2,[dict(result[0],status='SKIP')],[dict(result[0],assertions=0)]):
            self.assertFalse(validate_stage(cases,['a']))
        self.assertFalse(validate_stage(result,['a','b']))

    def test_unique_ids(self):
        with tempfile.TemporaryDirectory() as d, patch.dict('os.environ',GJ_PRIVATE=d):
            record_ids(planId=21)
            self.assertEqual(ids()['planId'],21)
            with self.assertRaises(ValueError):
                record_ids(planId=22)
            with self.assertRaises(ValueError):
                record_ids(batchId=0)
            self.assertEqual(ids(),{'planId':21})
            self.assertEqual([f.name for f in Path(d).iterdir()], ['ids.json'])
            if os.name == 'posix':
                self.assertEqual((Path(d)/'ids.json').stat().st_mode & 0o777,0o600)

    def test_child_requires_isolation_before_loading_old_data(self):
        from gj_run import run_stage
        with patch.dict(os.environ,{},clear=True):
            self.assertEqual(run_stage(lambda: self.fail("child started"),"g3"),3)

    def test_failures_record_positions_not_sensitive_details(self):
        with tempfile.TemporaryDirectory() as d, patch.dict(os.environ, GJ_PRIVATE=d), redirect_stdout(StringIO()):
            checks=Counter()
            checks.section("K01 test")
            checks.check(False, "private message")
            checks.check(True, "ok")
            checks.check(False, "private detail")
            entries=json.loads((Path(d)/'failures.json').read_text())
            self.assertEqual([e[:2] for e in entries],[[1,1],[1,3]])
            self.assertTrue(all(type(v) is int for e in entries for v in e))
            self.assertEqual(run.count_results(checks.cases,entries),(1,2))
            self.assertEqual(run.safe_error(b'  File "/secret/gj_fixture.py", line 23, in test\nValueError: private'),
                             {'file':'gj_fixture.py','line':23,'kind':'ValueError'})


    def test_company_approvers_distinct_and_authorized(self):
        from guojin_checks import two_approvers
        first=dict(userId=2,companyId=10,dataScope='ALL_COMPANY',permissions=['inv:approve'])
        second=dict(first,userId=3)
        self.assertTrue(two_approvers([first,second],10,1))
        for patch in [dict(userId=2),dict(userId=1),dict(companyId=11),dict(permissions=[]),dict(dataScope='ORG_TREE')]:
            self.assertFalse(two_approvers([first,dict(second,**patch)],10,1))

    def test_preflight_requires_migrated_empty_schema(self):
        fixture=dict(environment='gjtest-123456789abc', profile='offline',buildCommit='a'*40,
                     gatewayPort=18080,aiPort=18081)
        def probe(argv,**kwargs):
            if argv[:2]==['git','rev-parse']:
                return 'a'*40
            if argv[:2]==['git','status']:
                return b''
            if argv[:2]==['docker','inspect']:
                return fixture['environment']+' '+'a'*40+' offline healthy'
            if argv[:2]==['docker','port']:
                return '80/tcp -> 127.0.0.1:'+('18080' if argv[-1].endswith('gateway') else '18081')
            self.assertEqual(argv[:3],['docker','exec',fixture['environment']+'-postgres'])
            self.assertIn('BEGIN READ ONLY',argv[-1])
            self.assertIn('flyway_schema_history',argv[-1])
            return ready
        with patch('subprocess.check_output',side_effect=probe):
            ready='f'
            with self.assertRaises(run.Blocked):
                run.preflight(fixture,False)
            ready='t'
            self.assertEqual(run.preflight(fixture,False),'a'*40)

    def test_wrong_fixture(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d)/'fixture.json'
            save(f,dict(environment='shared',isolated=False))
            with patch('subprocess.run') as launch, redirect_stdout(StringIO()):
                self.assertEqual(run.main(['--fixture',str(f),'--out',d]),3)
                launch.assert_not_called()

    def test_run_files(self):
        import hashlib
        def child(cmd,env,**kw):
            stage=env['GJ_STAGE']
            target=Path(env['GJ_PRIVATE'])
            cases=[dict(id=i,assertions=1,status='PASS') for i in required('offline')[stage]]
            if stage=='flow':
                proof=json.loads(Path(__file__).with_name('gj_proof.example.json').read_text())
                for event in proof['audit']:
                    event['timestamp']=run.now()
                save(target/'proof.json',proof)
            save(target/'cases.json',cases)
            return SimpleNamespace(returncode=0)

        with tempfile.TemporaryDirectory() as d:
            out=Path(d)
            env='gjtest-123456789abc'
            fixture=dict(environment=env,buildCommit='a'*40,seed=42,fixtureVersion='v2',secondEmployeeNo='E002')
            args=SimpleNamespace(out=out,profile='offline')
            steps=list(required('offline'))
            meter=json.dumps(dict(environment=env,commit='a'*40,calls=0))
            with patch.object(run,'preflight',return_value='a'*40),patch('subprocess.run',side_effect=child), \
                    patch('subprocess.check_output',return_value=meter), redirect_stdout(StringIO()):
                self.assertEqual(run.execute(args,steps,fixture),0)
                with self.assertRaises(FileExistsError):
                    run.execute(args,steps,fixture)
            root=out/env
            data=json.loads((root/'run.json').read_text())
            self.assertEqual(data['status'],'PASS')
            self.assertEqual(data['objects']['planId'],21)
            self.assertEqual(data['externalModelCalls'],0)
            self.assertEqual(data['globalErrors'],[])
            self.assertEqual(len(data['stages']),10)
            for row in data['stages']:
                self.assertEqual(hashlib.sha256((root/row['evidence']).read_bytes()).hexdigest(),row['sha256'])
            self.assertEqual({p.name for p in root.iterdir()},{'evidence','run.json'})
            run.check_manifest(data,root)
            data['audit'][1]['targetId'] += 1
            with self.assertRaisesRegex(ValueError,'target audit'):
                run.check_manifest(data,root)
            data['audit'][1]['targetId'] -= 1
            data['plan']['currentRefs'].append('EVAL:88')
            with self.assertRaisesRegex(ValueError,'unfrozen'):
                run.check_manifest(data,root)
            data['plan']['currentRefs'].pop()
            save(root/data['stages'][1]['evidence'],{})
            with self.assertRaisesRegex(ValueError,'digest'):
                run.check_manifest(data,root)

    def test_ui_exception_does_not_turn_a_success_into_a_failed_assertion(self):
        for n, checks, expected_counts in [(0, [], (0,0,1)), (3, [], (3,0,1)), (3, [[1,3]], (2,1,0))]:
            def child(cmd,env,**kw):
                dest=Path(env['GJ_PRIVATE'])
                save(dest/'cases.json',[dict(id='COACH',status='FAIL',assertions=n)])
                save(dest/'failure.json',dict(step='demo-login',kind='AssertionError' if checks else 'TimeoutError'))
                save(dest/'failures.json',checks)
                return SimpleNamespace(returncode=1)
            with self.subTest(n=n,checks=checks), tempfile.TemporaryDirectory() as d, \
                    patch.object(run,'preflight',return_value='a'*40), patch('subprocess.run',side_effect=child), \
                    redirect_stdout(StringIO()):
                args=SimpleNamespace(out=Path(d),profile='offline')
                fixture=dict(environment='gjtest-uicount',fixtureVersion='v2',secondEmployeeNo='E002',seed=1,buildCommit='a'*40)
                self.assertEqual(run.execute(args,['preflight','ui'],fixture),1)
                data=json.loads((Path(d)/fixture['environment']/'run.json').read_text())
                row=data['stages'][1]
                self.assertEqual(data['status'],'FAIL')
                self.assertEqual((row['passed'],row['failed'],row['executionErrors']),expected_counts)
                self.assertEqual(row['failedSections'],1)
                self.assertEqual(row['uiStep'],'demo-login')

    def test_python_checks_survive_mixed_failure_and_interruption(self):
        for end, expected in [('summary',(2,2,1,0)), ('exception',(2,2,1,1)),
                              ('timeout',(2,2,1,1)), ('new-section',(2,2,2,1))]:
            def child(cmd,env,**kw):
                with patch.dict(os.environ,env,clear=True):
                    checks=Counter()
                    checks.section("K01 test")
                    checks.check(True, "ok")
                    checks.check(False, "private")
                    checks.check(False, "private")
                    checks.check(True, "ok")
                    if end=='summary':
                        return SimpleNamespace(returncode=checks.summary("test"))
                    if end=='timeout':
                        raise run.subprocess.TimeoutExpired(cmd,600)
                    if end=='new-section':
                        checks.section("K02 interrupted")
                    return SimpleNamespace(returncode=1,stderr=b"RuntimeError: private\n")
            with self.subTest(end=end), tempfile.TemporaryDirectory() as d, \
                    patch.object(run,'preflight',return_value='a'*40), patch('subprocess.run',side_effect=child), \
                    redirect_stdout(StringIO()):
                args=SimpleNamespace(out=Path(d),profile='offline')
                fixture=dict(environment='gjtest-mixed',fixtureVersion='v2',secondEmployeeNo='E002',seed=1,buildCommit='a'*40)
                self.assertEqual(run.execute(args,['preflight','g1'],fixture),1)
                data=json.loads((Path(d)/fixture['environment']/'run.json').read_text())
                row=data['stages'][1]
                self.assertEqual(data['status'],'FAIL')
                self.assertEqual((row['passed'],row['failed'],row['failedSections'],row['executionErrors']),expected)
                self.assertNotIn("private",json.dumps(data))

    def test_strict_partial_is_not_full_acceptance(self):
        with tempfile.TemporaryDirectory() as d, patch.object(run, 'preflight', return_value='a'*40), redirect_stdout(StringIO()):
            args=SimpleNamespace(out=Path(d),profile='offline',require_full=True,only='preflight')
            f=dict(environment='gjtest-123456789abc',fixtureVersion='v2',secondEmployeeNo='E002',seed=1,buildCommit='a'*40)
            self.assertEqual(run.execute(args,['preflight'],f),4)
            data=json.loads((Path(d)/f['environment']/'run.json').read_text())
            self.assertEqual(data['status'],'PARTIAL')

    def test_internal_bridge_must_be_private_and_exclusive(self):
        name='gjtest-123456789abc'
        network=name+'-isolated'
        good={network:{'IPAddress':'172.24.0.3'}}
        with patch('subprocess.check_output',side_effect=['true',json.dumps(good)]):
            self.assertEqual(run.internal_host(name,name+'-hr'),'172.24.0.3')
        for flag,links in [('false',good), ('true',{**good,'other':{}}),
                           ('true',{network:{'IPAddress':'127.0.0.1'}}), ('true',{network:{'IPAddress':'8.8.8.8'}})]:
            with patch('subprocess.check_output',side_effect=[flag,json.dumps(links)]), self.assertRaises(run.Blocked):
                run.internal_host(name,name+'-hr')

    def test_malformed_child(self):
        def child(cmd,env,**kw):
            save(Path(env['GJ_PRIVATE'])/'cases.json',[{'id':'ISOLATED'}])
            return SimpleNamespace(returncode=0)
        with tempfile.TemporaryDirectory() as d:
            out=Path(d)
            args=SimpleNamespace(out=out,profile='offline')
            f=dict(environment='gjtest-malformed',fixtureVersion='v2',secondEmployeeNo='E002',seed=1,buildCommit='a'*40)
            with patch.object(run,'preflight',return_value='a'*40), \
                    patch('subprocess.run',side_effect=child),redirect_stdout(StringIO()):
                self.assertEqual(run.execute(args,list(required('offline')),f),1)
            data=json.loads((out/f['environment']/'run.json').read_text())
            self.assertEqual(data['stages'][1]['status'],'FAIL')
            self.assertEqual(data['stages'][2]['status'],'NOT_RUN')

    def test_aborted_manifest(self):
        with tempfile.TemporaryDirectory() as d:
            out=Path(d)
            args=SimpleNamespace(out=out,profile='offline')
            f=dict(environment='gjtest-failure',fixtureVersion='v2',secondEmployeeNo='E002',seed=1,buildCommit='a'*40)
            with patch.object(run,'preflight',return_value='a'*40), \
                    patch('subprocess.run',return_value=SimpleNamespace(returncode=1)) as child,redirect_stdout(StringIO()):
                self.assertEqual(run.execute(args,list(required('offline')),f),1)
            self.assertEqual(child.call_count,1)
            data=json.loads((out/f['environment']/'run.json').read_text())
            self.assertEqual([x['status'] for x in data['stages']],['PASS','FAIL']+['NOT_RUN']*8)
