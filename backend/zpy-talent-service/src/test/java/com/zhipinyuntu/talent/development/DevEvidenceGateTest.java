package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.talent.development.DevEvidenceGate.GateResult;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RuleConfigInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * DevEvidenceGate 证据完备度门禁单测（含「未审批校准存在但正式表为空仍 INSUFFICIENT」与禁读校准表证明）。
 */
class DevEvidenceGateTest {

    private final DevRepository repository = mock(DevRepository.class);
    private final DevEvidenceGate gate = new DevEvidenceGate(repository);

    private final EmployeeInfo emp = DevTestFixtures.employee(3L, 10L, 50L);
    private final KbPackageInfo pkg = DevTestFixtures.kbPackage();
    private final PositionInfo currentPos = DevTestFixtures.position(50L, "投行承做岗", "投行");
    private final PositionInfo targetPos = DevTestFixtures.position(60L, "投行项目负责人岗", "投行");

    @BeforeEach
    void setUp() {
        when(repository.findActiveDevGateRule(DevTestFixtures.COMPANY_ID))
                .thenReturn(DevTestFixtures.ruleConfig());
        when(repository.findPosition(eq(DevTestFixtures.COMPANY_ID), org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(inv -> {
                    long id = inv.getArgument(1);
                    return id == 60L ? targetPos : currentPos;
                });
        when(repository.findCompetencyItems(DevTestFixtures.COMPANY_ID, pkg.id()))
                .thenReturn(List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
    }

    @Test
    void unapprovedCalibrationPresentButOfficialTableEmptyIsInsufficientAndNeverReadsCalibration() {
        // 场景设定：员工存在 2 条已核实项目与有效意愿，且盘点表里有未审批校准草稿，但表 19 正式评价为 0
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(0L);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(List.of());
        when(repository.findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L))
                .thenReturn(List.of(DevTestFixtures.project(5L), DevTestFixtures.project(6L)));
        WishInfo validWish = DevTestFixtures.wish(3L, 3L, 1, "SUBMITTED", "EMPLOYEE_SELF",
                LocalDate.now().plusDays(60));
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(validWish);

        GateResult result = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);

        assertThat(result.level()).isEqualTo("INSUFFICIENT");
        assertThat(result.checks()).containsEntry("hasOfficialEval", false)
                .containsEntry("hasProjectEvidence", true)
                .containsEntry("hasValidWish", true);
        assertThat(result.missingItems()).extracting(m -> m.get("code"))
                .containsExactly("MISSING_OFFICIAL_EVAL");

        // 严格验证：只调用了表 19 正式评价读取与白名单证据方法，从未触碰任何校准草稿/洞察方法
        verify(repository).countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L);
        verify(repository).findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt());
        verify(repository).findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L);
        verify(repository).findLatestWish(DevTestFixtures.COMPANY_ID, 3L);
        verify(repository).findPosition(eq(DevTestFixtures.COMPANY_ID), org.mockito.ArgumentMatchers.anyLong());
        verify(repository).findCompetencyItems(DevTestFixtures.COMPANY_ID, pkg.id());
        verify(repository).findActiveDevGateRule(DevTestFixtures.COMPANY_ID);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void repositorySourceAndMethodsNeverReferenceCalibrationOrAiInsightTables() throws Exception {
        for (Method m : DevRepository.class.getDeclaredMethods()) {
            assertThat(m.getName().toLowerCase(Locale.ROOT)).doesNotContain("calibration");
        }
        Path p = locateRepoSource();
        assertThat(p).isNotNull();
        String source = Files.readString(p);
        assertThat(source)
                .doesNotContain("talent_inventory_calibrations")
                .doesNotContain("inventory_calibrations")
                .doesNotContain("ai_insight_json")
                .doesNotContain("UPDATE talent_svc.talent_employees");
    }

    private static Path locateRepoSource() {
        String rel = "src/main/java/com/zhipinyuntu/talent/development/repository/DevRepository.java";
        Path[] candidates = {
                Path.of(rel),
                Path.of("zpy-talent-service", rel),
                Path.of("backend", "zpy-talent-service", rel),
                Path.of("..", rel)
        };
        for (Path c : candidates) {
            if (Files.exists(c)) {
                return c;
            }
        }
        return null;
    }

    @Test
    void allEvidencePresentReturnsSufficient() {
        stubEvidence(2L, List.of(DevTestFixtures.project(5L)), validWish("EMPLOYEE_SELF"),
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("SUFFICIENT");
        assertThat(r.missingItems()).isEmpty();
        assertThat(r.checks()).containsEntry("hasOfficialEval", true)
                .containsEntry("hasProjectEvidence", true)
                .containsEntry("hasValidWish", true)
                .containsEntry("hasCompetencyStandard", true);
    }

    @Test
    void missingOnlyProjectsReturnsPartialWithAssumptions() {
        stubEvidence(1L, List.of(), validWish("EMPLOYEE_SELF"),
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("PARTIAL");
        assertThat(r.checks()).containsEntry("hasOfficialEval", true)
                .containsEntry("hasProjectEvidence", false)
                .containsEntry("hasValidWish", true);
        assertThat(r.missingItems()).extracting(m -> m.get("code")).containsExactly("MISSING_PROJECT_EXP");
        assertThat(r.assumptions()).isNotEmpty();
    }

    @Test
    void missingOnlyCompetencyReturnsPartial() {
        stubEvidence(1L, List.of(DevTestFixtures.project(5L)), validWish("EMPLOYEE_SELF"), List.of());
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("PARTIAL");
        assertThat(r.missingItems()).extracting(m -> m.get("code"))
                .containsExactly("MISSING_COMPETENCY_STANDARD");
    }

    @Test
    void missingBothProjectsAndCompetencyWithCoreEvidenceStillPartial() {
        stubEvidence(1L, List.of(), validWish("EMPLOYEE_SELF"), List.of());
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("PARTIAL");
        assertThat(r.missingItems()).hasSize(2);
    }

    @Test
    void withdrawnLatestWishHasNoCurrentWishAndIsInsufficient() {
        WishInfo withdrawn = DevTestFixtures.wish(12L, 3L, 3, "WITHDRAWN", "EMPLOYEE_SELF",
                LocalDate.now().plusDays(60));
        // findLatestWish 只返回 version_no 最大一行（WITHDRAWN），绝不回捞旧的 SUBMITTED 行冒充有效
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(1L);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(List.of(DevTestFixtures.evalRow(10L, "2026H1", "A", "HIGH")));
        when(repository.findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L))
                .thenReturn(List.of(DevTestFixtures.project(5L)));
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(withdrawn);

        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("INSUFFICIENT");
        assertThat(r.currentValidWish()).isNull();
        assertThat(r.checks()).containsEntry("hasValidWish", false);
        assertThat(r.missingItems()).extracting(m -> m.get("code")).contains("MISSING_WISH");
    }

    @Test
    void expiredWishProducesWishExpiredCodeAndInsufficient() {
        WishInfo expired = DevTestFixtures.wish(11L, 3L, 2, "SUBMITTED", "EMPLOYEE_SELF",
                LocalDate.now().minusDays(1));
        stubEvidence(1L, List.of(DevTestFixtures.project(5L)), expired,
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("INSUFFICIENT");
        assertThat(r.currentValidWish()).isNull();
        assertThat(r.missingItems()).extracting(m -> m.get("code")).containsExactly("WISH_EXPIRED");
    }

    @Test
    void wishValidOnTodayBoundaryCountsAsValid() {
        WishInfo todayWish = DevTestFixtures.wish(11L, 3L, 2, "SUBMITTED", "EMPLOYEE_SELF", LocalDate.now());
        stubEvidence(1L, List.of(DevTestFixtures.project(5L)), todayWish,
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.level()).isEqualTo("SUFFICIENT");
        assertThat(r.currentValidWish()).isEqualTo(todayWish);
    }

    @Test
    void ruleConfigThresholdsMinOfficialEvalsAndMinProjectsAreApplied() {
        RuleConfigInfo customRule = new RuleConfigInfo(901L, 4,
                "{\"minOfficialEvals\":2,\"minProjects\":2}");
        when(repository.findActiveDevGateRule(DevTestFixtures.COMPANY_ID)).thenReturn(customRule);
        stubEvidence(1L, List.of(DevTestFixtures.project(5L)), validWish("EMPLOYEE_SELF"),
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));

        GateResult r1 = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r1.level()).isEqualTo("INSUFFICIENT");

        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(2L);
        GateResult r2 = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r2.level()).isEqualTo("PARTIAL");
        assertThat(r2.checks()).containsEntry("hasOfficialEval", true).containsEntry("hasProjectEvidence", false);
    }

    @Test
    void everyMissingItemHasAllFiveRequiredFieldsAndValidActionRoute() {
        stubEvidence(0L, List.of(), null, List.of());
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.missingItems()).hasSize(4);
        for (Map<String, Object> item : r.missingItems()) {
            for (String key : List.of("code", "label", "reason", "actionHint", "actionRoute")) {
                assertThat(item.get(key)).isInstanceOf(String.class);
                assertThat((String) item.get(key)).isNotBlank();
            }
            assertThat((String) item.get("actionRoute")).startsWith("/talent/");
        }
        assertThat(r.missingItems().stream().map(m -> (String) m.get("actionRoute")).toList())
                .contains("/talent/inventory", "/talent/my-development", "/talent/development/3");
    }

    @Test
    void managerRecordedWishKeepsHasValidWishTrueAndAddsVerificationAssumption() {
        stubEvidence(1L, List.of(DevTestFixtures.project(5L)), validWish("MANAGER_RECORDED"),
                List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        GateResult r = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(r.checks()).containsEntry("hasValidWish", true);
        assertThat(r.assumptions()).anyMatch(s -> s.contains("代录"));
    }

    @Test
    void competencyMatchingPrefersTargetPositionThenFallsBackToFamily() {
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(1L);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(List.of(DevTestFixtures.evalRow(10L, "2026H1", "A", "HIGH")));
        when(repository.findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L))
                .thenReturn(List.of(DevTestFixtures.project(5L)));
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(validWish("EMPLOYEE_SELF"));

        List<CompetencyInfo> mixed = List.of(
                DevTestFixtures.competency(1L, "C_OTHER", 70L, "投行", "D1"),
                DevTestFixtures.competency(2L, "C_TARGET", 60L, "投行", "D2"),
                DevTestFixtures.competency(3L, "C_FAM", null, "投行", "D3"));
        when(repository.findCompetencyItems(DevTestFixtures.COMPANY_ID, pkg.id())).thenReturn(mixed);

        GateResult exact = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 60L, pkg, null);
        assertThat(exact.competencyRequirements()).extracting(CompetencyInfo::itemCode)
                .containsExactly("C_TARGET");

        when(repository.findPosition(DevTestFixtures.COMPANY_ID, 80L))
                .thenReturn(DevTestFixtures.position(80L, "研究岗", "研究"));
        when(repository.findPosition(DevTestFixtures.COMPANY_ID, 81L))
                .thenReturn(DevTestFixtures.position(81L, "投行陌生岗", "投行"));
        GateResult famFallback = gate.evaluate(DevTestFixtures.COMPANY_ID, emp, 81L, pkg, null);
        // 投行岗位无 position_id 精确匹配项（C_OTHER 属 position 70，但 family 匹配）时返回岗位族匹配项
        assertThat(famFallback.competencyRequirements()).isNotEmpty();
        assertThat(famFallback.competencyRequirements()).allMatch(c ->
                c.jobFamily() == null || c.jobFamily().equals("投行"));
    }

    private void stubEvidence(long officialCount, List<ProjectInfo> projects, WishInfo latestWish,
                              List<CompetencyInfo> competencies) {
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(officialCount);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(officialCount == 0 ? List.of() : List.of(DevTestFixtures.evalRow(10L, "2026H1", "A", "HIGH")));
        when(repository.findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(projects);
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(latestWish);
        when(repository.findCompetencyItems(DevTestFixtures.COMPANY_ID, pkg.id())).thenReturn(competencies);
    }

    private static WishInfo validWish(String sourceType) {
        return DevTestFixtures.wish(3L, 3L, 1, "SUBMITTED", sourceType, LocalDate.now().plusDays(90));
    }
}
