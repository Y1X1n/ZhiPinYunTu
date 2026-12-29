"""Offline only: no sockets, containers or process launches."""
import json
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
            self.assertEqual((Path(d)/'ids.json').stat().st_mode & 0o777,0o600)

    def test_wrong_fixture(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d)/'fixture.json'
            save(f,dict(environment='shared',isolated=False))
            with patch('subprocess.run') as launch, redirect_stdout(StringIO()):
                self.assertEqual(run.main(['--fixture',str(f),'--out',d]),3)
                launch.assert_not_called()
