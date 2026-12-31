"""仅使用合成数据，可独立运行，不创建连接。"""
import unittest

from guojin_checks import frozen_score_matches, evaluation_sql, approval_pair_valid, score_matches, verify_development


class ReadOnlyChecks(unittest.TestCase):
    def setUp(self):
        self.failures = []
        self.requested = []
        self.batch = {"id": 6, "status": "APPROVED", "currentRevision": 2}
        self.log = [{"id": 12, "revision": 2, "action": "APPROVE", "operatorId": 2},
                    {"id": 10, "revision": 2, "action": "SUBMIT", "operatorId": 1}]
        self.evaluation = {"evalId": 16, "batchId": 6, "refId": "EVAL:16",
                           "performanceRating": "A", "potentialLevel": "HIGH"}
        self.snapshot = {"employeeId": 3, "officialEvaluations": [self.evaluation],
                         "wish": {"refId": "WISH:8", "wishId": 8},
                         "allowedRefIds": ["EVAL:16", "WISH:8"], "evidenceAssessment": {"level": "PARTIAL"}}
        self.action = {"evidenceLevel": "MEDIUM", "evidenceRefs": [{"id": "EVAL:16", "type": "EVAL"}]}
        self.evaluation["batchRevision"] = 2
        self.ids = dict(employeeId=3,planId=21,batchId=6,revision=2,wishId=8)
        row = {"id": 21, "employeeId": 3, "generationStatus": "DONE", "status": "CONFIRMED", "wishId":8}
        self.responses = {

            "/talent/dev/plans/21": dict(row, evidenceLevel="PARTIAL", evidenceSnapshot=self.snapshot,
                                         currentDraft={"stages": [{"actions": [dict(self.action)]}]},
                                         aiDraft={"stages": [{"actions": [self.action]}]}),
            "/talent/dev/employees/3": {"employee": {"employeeId": 3}, "officialEvaluations": [dict(self.evaluation)]},
            "/talent/inventory/batches/6": self.batch,
            "/talent/inventory/batches/6/approvals": self.log,
        }

    def data(self, method, path, **kwargs):
        self.assertEqual(method, "GET")
        self.requested.append(path)
        return self.responses[path]

    def check(self, cond, message):
        if not cond:
            self.failures.append(message)

    def test_locked_rule_accepts_normalized_alias_and_checks_identity(self):
        weights = dict(COVERAGE=40,STAR_PROBE=15,QUESTION_QUALITY=15,ANCHOR_FEEDBACK=15,ATTRACTION_COMPLIANCE=15)
        source = dict(weights=weights,compliance=dict(promiseDeductionPerHit=" 7 "))
        frozen = dict(source,promiseDeductionPerHit=" 7 ")
        row = dict(config_json=source,frozen_rule=frozen,rule_config_id=8,snapshot_rule_id=8,score_rule_version=2)
        self.assertTrue(frozen_score_matches(row))
        for invalid in [dict(snapshot_rule_id=7),dict(score_rule_version=1),dict(frozen_rule=source),
                        dict(frozen_rule=dict(frozen,promiseDeductionPerHit=9))]:
            self.assertFalse(frozen_score_matches(dict(row,**invalid)))
        wrapped = dict(coachScore=source)
        self.assertTrue(frozen_score_matches(dict(row,config_json=wrapped,frozen_rule=dict(wrapped,**frozen))))

    def test_score_decimal_and_bounds(self):
        row = {"dimensionCode": "COVERAGE", "weight": 1, "rawScore": 70, "adjustedScore": "62.25"}
        result = {"overallScore": 62.3, "dimensionScores": [row]}
        self.assertTrue(score_matches(result, {"COVERAGE":1}))
        for invalid in [dict(result, overallScore=62.2), dict(result, dimensionScores=[row, row]),
                        dict(result, dimensionScores=[dict(row, weight=0)]),
                        dict(result, dimensionScores=[dict(row, rawScore=-1)]),
                        dict(result, dimensionScores=[dict(row, adjustedScore="NaN")])]:
            with self.subTest(invalid=invalid):
                self.assertFalse(score_matches(invalid, {"COVERAGE":1}))

    def test_score_uses_adjusted_weights(self):
        rows = [{"dimensionCode": "A", "weight": 25, "rawScore": 50, "adjustedScore": 50},
                {"dimensionCode": "B", "weight": 75, "rawScore": 80, "adjustedScore": 70}]
        self.assertTrue(score_matches({"dimensionScores": rows, "overallScore": 65}, {"A":25,"B":75}))

    def test_current_revision_and_latest_submit(self):
        self.assertTrue(approval_pair_valid(self.batch, self.log))
        self.assertFalse(approval_pair_valid(dict(self.batch, currentRevision=3), self.log))
        self.log.append({"id": 11, "revision": 2, "action": "WITHDRAW", "operatorId": 1})
        self.assertFalse(approval_pair_valid(self.batch, self.log))

    def test_full_link(self):
        verify_development(self, self, self.ids)
        self.assertEqual(self.failures, [])
        self.assertCountEqual(self.requested, self.responses)

    def assert_rejected(self, reason):
        verify_development(self, self, self.ids)
        self.assertTrue(any(reason in msg for msg in self.failures), self.failures)

    def test_plan_absent(self):
        self.responses["/talent/dev/plans/21"]["generationStatus"] = "FAILED"
        self.assert_rejected("可找到")

    def test_self_approval(self):
        self.log[0]["operatorId"] = 1
        self.assert_rejected("两人")

    def test_unapproved_batch(self):
        self.batch["status"] = "SUBMITTED"
        self.assert_rejected("批次已批准")

    def test_changed_batch(self):
        self.evaluation["batchId"] = 20
        self.assert_rejected("正式评价")

    def test_changed_rating(self):
        self.evaluation["performanceRating"] = "B"
        self.assert_rejected("正式评价")

    def test_other_employee(self):
        self.snapshot["employeeId"] = 7
        self.assert_rejected("同一人")

    def test_partial_cannot_be_high(self):
        self.action["evidenceLevel"] = "HIGH"
        self.assert_rejected("MEDIUM")

    def test_missing_wish(self):
        self.snapshot["wish"] = None
        self.assert_rejected("有效意愿")

    def test_unfrozen_reference_even_if_in_allowlist(self):
        self.action["evidenceRefs"][0]["id"] = "EVAL:88"
        self.snapshot["allowedRefIds"].append("EVAL:88")
        self.assert_rejected("措施均引用")

    def test_missing_reference(self):
        self.action["evidenceRefs"] = []
        self.assert_rejected("措施均引用")

    def test_final_draft(self):
        self.responses["/talent/dev/plans/21"]["currentDraft"]["stages"][0]["actions"][0]["evidenceRefs"]=[{"id":"EVAL:88"}]
        self.assert_rejected("措施均引用")

    def test_no_older_fallback(self):
        self.responses["/talent/dev/plans/22"]=dict(self.responses["/talent/dev/plans/21"],id=22,generationStatus="FAILED")
        self.ids['planId']=22
        self.assert_rejected("可找到")
        self.assertNotIn('/talent/dev/plans/21',self.requested)

    def test_lookup_requires_positive_company_employee_and_evaluation_ids(self):
        stmt=evaluation_sql(2,3,16)
        self.assertIn('company_id=2 AND employee_id=3',stmt)
        self.assertIn('WHERE id=16',stmt)
        for args in [(None,3,16),(2,0,16),(2,3,True),(2,3,-1),(2,3,'16')]:
            with self.assertRaises(ValueError):
                evaluation_sql(*args)

    def test_history(self):
        from gj_run import Blocked
        self.responses["/talent/dev/employees/3"]["officialEvaluations"]=[]
        with self.assertRaises(Blocked):
            verify_development(self,self,self.ids)
        verify_development(self,self,self.ids,lambda key: self.evaluation)
        self.assertFalse(self.failures)
        verify_development(self,self,self.ids,lambda key: dict(self.evaluation,batchRevision=9))
        self.assertTrue(self.failures)

    def test_locked_score(self):
        from guojin_checks import DIMENSIONS
        row=dict(dimensionCode="COVERAGE",weight=100,rawScore=90,adjustedScore=90)
        self.assertFalse(score_matches(dict(dimensionScores=[row],overallScore=90),DIMENSIONS))
