"""Arithmetic boundary cases only. No independent holdout or trial evidence."""
import unittest
from gj_metrics import ROLES, DIMS, inventory, online, blind, pilot


def rows(n):
    return [dict(id=f'{r}-{i}',role=r) for r in ROLES for i in range(n)]


def pair_data():
    data=dict(independent=True,sealed=True,blinded=True,holdout=rows(12),pairs=rows(5))
    for i,row in enumerate(data['holdout']):
        size = i%12
        row['expected'] = [] if size>=10 else ['S','T'] if size>=8 else ['R']
        row['actual'] = row['expected'][:]
    for row in data['pairs']:
        row['judges'] = ['x','y']
        for v in ['baseline','candidate']:
            row[v]=dict(redFlag=False,**{k:[2,2] for k in DIMS})
    return data


class MetricTests(unittest.TestCase):
    def test_nearest_rank_and_failures(self):
        data=dict(rowCounts=[2000,200,500],batches=[
            dict(id=str(i),success=True,elapsedMs=9000 if i<4 else 8000) for i in range(23)])
        self.assertTrue(inventory(data)['passed'])
        data['batches'][-1]['elapsedMs']=8001
        self.assertEqual(inventory(data)['p95Ms'],8001)
        self.assertFalse(inventory(data)['passed'])
        data['batches'][0]['success']=False
        self.assertEqual(inventory(data)['failed'],1)

    def test_healthy_online_does_not_hide_fallback(self):
        data=dict(sessions=rows(5),editableAsr=True,separateTts=True,deniedReplay=True)
        for row in data['sessions']:
            row['turns']=[dict(status='OK',elapsedMs=12000) for _ in range(3)]
        self.assertTrue(online(data)['passed'])
        data['sessions'][0]['turns'].append(dict(status='FALLBACK',elapsedMs=45001))
        result=online(data)
        self.assertFalse(result['passed'])
        self.assertEqual(result['validTurns'],60)
        self.assertEqual(result['failures'],dict(FALLBACK=1,over45s=1))

    def test_holdout_exact_role_and_zero_controls(self):
        data=pair_data()
        for i in (0,1,12,13):
            data['holdout'][i]['actual']=[]
        self.assertTrue(blind(data)['passed'])
        data['holdout'][13]['actual']=['R']
        data['holdout'][2]['actual']=[]
        self.assertFalse(blind(data)['passed'])
        data['holdout'][2]['actual']=['R']
        data['holdout'][10]['actual']=['S']
        self.assertFalse(blind(data)['passed'])

    def test_disagreement_and_red_flag(self):
        data=pair_data()
        row=data['pairs'][0]
        row['candidate']['probe']=[0,2]
        with self.assertRaises(ValueError):
            blind(data)
        row.update(third='z')
        row['candidate']['resolved']={'probe':1}
        self.assertTrue(blind(data)['passed'])
        self.assertEqual(blind(data)['adjudicated'],1)
        row['candidate']['redFlag']=True
        self.assertFalse(blind(data)['passed'])

    def test_paired_threshold_and_sensitive_veto(self):
        data=dict(enrolled=9,participants=rows(2))
        for i,row in enumerate(data['participants']):
            before=dict(supported=5,applicable=10,sensitive=1,unproductive=1)
            row.update(order='BA' if i%2 else 'AB',voluntary=True,differentCandidates=True,
                       before=before,after=dict(before,supported=6 if i<6 else 5))
        result=pilot(data)
        self.assertEqual((result['passed'],result['medianGainPP'],result['improved'],result['missing']),(True,10,6,1))
        data['participants'][0]['after']['sensitive']=2
        self.assertFalse(pilot(data)['passed'])
        data['participants'].pop()
        with self.assertRaises(ValueError):
            pilot(data)
