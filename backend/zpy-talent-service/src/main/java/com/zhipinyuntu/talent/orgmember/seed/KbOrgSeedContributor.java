package com.zhipinyuntu.talent.orgmember.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.kb.KbVectorSyncService;
import com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs;
import com.zhipinyuntu.talent.seed.TenantSeedContext;
import com.zhipinyuntu.talent.seed.TenantSeedContributor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * KB-ORG 租户种子贡献者（order=10）。全部 INSERT 均 ON CONFLICT DO NOTHING 幂等，
 * 且严格只写 §0.3 归属 KB-ORG 的表，不写盘点/对练/发展草稿业务表。
 */
@Component
public class KbOrgSeedContributor implements TenantSeedContributor {

    private final ObjectMapper objectMapper;
    private final KbVectorSyncService vectorSyncService;

    public KbOrgSeedContributor(ObjectMapper objectMapper, KbVectorSyncService vectorSyncService) {
        this.objectMapper = objectMapper;
        this.vectorSyncService = vectorSyncService;
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public void seed(TenantSeedContext context) {
        long companyId = context.companyId();
        long operatorUserId = context.operatorUserId();
        JdbcClient jdbc = context.jdbcClient();

        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))")
                .param("lockKey", "kb-org-seed:" + companyId)
                .query((rs, rowNum) -> 0)
                .single();

        seedOrgs(jdbc, companyId);
        Map<String, Long> orgIds = queryIdMap(jdbc,
                "SELECT id, org_code FROM talent_svc.talent_orgs WHERE company_id = :companyId", companyId);

        seedJobLevels(jdbc, companyId);
        seedPositions(jdbc, companyId, orgIds);
        Map<String, Long> positionIds = queryIdMap(jdbc,
                "SELECT id, position_code FROM talent_svc.talent_positions WHERE company_id = :companyId", companyId);

        seedEmployees(jdbc, companyId, orgIds, positionIds);
        Map<String, Long> employeeIds = queryIdMap(jdbc,
                "SELECT id, employee_no FROM talent_svc.talent_employees WHERE company_id = :companyId", companyId);
        seedProjects(jdbc, companyId, operatorUserId, employeeIds);

        long kbPackageId = seedKnowledgePackage(jdbc, companyId, operatorUserId, positionIds);
        context.ids().put("kbPackageId", kbPackageId);

        long inventoryRuleId = seedActiveRule(jdbc, companyId, operatorUserId, "INVENTORY",
                DefaultRuleConfigs.inventory());
        long coachRuleId = seedActiveRule(jdbc, companyId, operatorUserId, "COACH_SCORE",
                DefaultRuleConfigs.coachScore());
        long devRuleId = seedActiveRule(jdbc, companyId, operatorUserId, "DEV_GATE",
                DefaultRuleConfigs.devGate());
        context.ids().put("inventoryRuleConfigId", inventoryRuleId);
        context.ids().put("coachRuleConfigId", coachRuleId);
        context.ids().put("devRuleConfigId", devRuleId);

        if (vectorSyncService != null) {
            vectorSyncService.syncAfterCommit(companyId, kbPackageId);
        }
    }

    private void seedOrgs(JdbcClient jdbc, long companyId) {
        Map<String, Long> knownIds = new HashMap<>();
        List<DemoRosterBaseline.OrgSeed> sorted = DemoRosterBaseline.orgs().stream()
                .sorted(Comparator.comparingInt(DemoRosterBaseline.OrgSeed::level)
                        .thenComparingInt(DemoRosterBaseline.OrgSeed::sortOrder))
                .toList();
        for (DemoRosterBaseline.OrgSeed org : sorted) {
            Long parentId = org.parentCode() == null ? null : knownIds.get(org.parentCode());
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_orgs
                              (company_id, org_code, org_name, parent_id, org_level, sort_order, enabled)
                            VALUES (:companyId, :orgCode, :orgName, :parentId, :orgLevel, :sortOrder, TRUE)
                            ON CONFLICT DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("orgCode", org.code())
                    .param("orgName", org.name())
                    .param("parentId", parentId, Types.BIGINT)
                    .param("orgLevel", org.level())
                    .param("sortOrder", org.sortOrder())
                    .update();
            Long id = findIdByCode(jdbc, "talent_orgs", "org_code", companyId, org.code());
            if (id != null) {
                knownIds.put(org.code(), id);
            }
        }
    }

    private void seedJobLevels(JdbcClient jdbc, long companyId) {
        for (String family : DemoRosterBaseline.jobFamilies()) {
            for (DemoRosterBaseline.LevelSeed level : DemoRosterBaseline.jobLevels(family)) {
                jdbc.sql("""
                                INSERT INTO talent_svc.talent_job_levels
                                  (company_id, job_family, level_code, level_name, level_rank)
                                VALUES (:companyId, :jobFamily, :levelCode, :levelName, :levelRank)
                                ON CONFLICT DO NOTHING
                                """)
                        .param("companyId", companyId)
                        .param("jobFamily", family)
                        .param("levelCode", level.code())
                        .param("levelName", level.name())
                        .param("levelRank", level.rank())
                        .update();
            }
        }
    }

    private void seedPositions(JdbcClient jdbc, long companyId, Map<String, Long> orgIds) {
        for (DemoRosterBaseline.PositionSeed p : DemoRosterBaseline.positions()) {
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_positions
                              (company_id, position_code, position_name, org_id, job_family, min_level, max_level,
                               is_key_position, min_successors, enabled)
                            VALUES (:companyId, :positionCode, :positionName, :orgId, :jobFamily,
                                    :minLevel, :maxLevel, :keyPosition, :minSuccessors, TRUE)
                            ON CONFLICT DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("positionCode", p.code())
                    .param("positionName", p.name())
                    .param("orgId", orgIds.get(p.orgCode()), Types.BIGINT)
                    .param("jobFamily", p.jobFamily())
                    .param("minLevel", p.minLevel(), Types.VARCHAR)
                    .param("maxLevel", p.maxLevel(), Types.VARCHAR)
                    .param("keyPosition", p.keyPosition())
                    .param("minSuccessors", p.minSuccessors())
                    .update();
        }
    }

    private void seedEmployees(JdbcClient jdbc, long companyId, Map<String, Long> orgIds,
                               Map<String, Long> positionIds) {
        for (DemoRosterBaseline.EmployeeBaseline emp : DemoRosterBaseline.employees()) {
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_employees
                              (company_id, employee_no, display_name, org_id, position_id, job_family, job_level,
                               hire_date, employment_status)
                            VALUES (:companyId, :employeeNo, :displayName, :orgId, :positionId, :jobFamily,
                                    :jobLevel, CAST(:hireDate AS DATE), 'ACTIVE')
                            ON CONFLICT DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("employeeNo", emp.employeeNo())
                    .param("displayName", emp.displayName())
                    .param("orgId", orgIds.get(emp.orgCode()), Types.BIGINT)
                    .param("positionId", positionIds.get(emp.positionCode()), Types.BIGINT)
                    .param("jobFamily", emp.jobFamily())
                    .param("jobLevel", emp.jobLevel())
                    .param("hireDate", emp.hireDate().toString())
                    .update();
        }
    }

    private void seedProjects(JdbcClient jdbc, long companyId, long operatorUserId,
                              Map<String, Long> employeeIds) {
        List<DemoRosterBaseline.EmployeeBaseline> firstTwenty = DemoRosterBaseline.employees().subList(0, 20);
        for (DemoRosterBaseline.EmployeeBaseline emp : firstTwenty) {
            Long employeeId = employeeIds.get(emp.employeeNo());
            if (employeeId == null) {
                continue;
            }
            String[] dims = skillDimensions(emp.jobFamily());
            for (int index = 1; index <= 2; index++) {
                String projectCode = "PRJ-" + emp.employeeNo() + "-" + index;
                String projectName = projectName(emp.jobFamily(), index);
                String role = index == 1 ? "核心模块负责人" : "项目核心成员";
                String outcome = "完成 " + (index * 3 + 2) + " 个关键业务模块交付，交叉核验 "
                        + (index * 14 + 12) + " 份样本材料，按期完成率 100%，复核一次通过且沉淀 "
                        + (index + 2) + " 份标准化操作清单（虚构演示项目成果）";
                jdbc.sql("""
                                INSERT INTO talent_svc.talent_employee_projects
                                  (company_id, employee_id, project_code, project_name, project_type,
                                   role_in_project, start_date, end_date, outcome_summary, skill_tags,
                                   source_type, verification_status, verified_by)
                                VALUES (:companyId, :employeeId, :projectCode, :projectName, :projectType,
                                        :role, CAST(:startDate AS DATE), CAST(:endDate AS DATE), :outcome,
                                        CAST(:skillTags AS jsonb), 'IMPORT', 'VERIFIED', :verifiedBy)
                                ON CONFLICT DO NOTHING
                                """)
                        .param("companyId", companyId)
                        .param("employeeId", employeeId)
                        .param("projectCode", projectCode)
                        .param("projectName", projectName)
                        .param("projectType", projectType(emp.jobFamily()))
                        .param("role", role)
                        .param("startDate", "2025-0" + (index * 2) + "-01")
                        .param("endDate", "2025-0" + (index * 2 + 2) + "-28")
                        .param("outcome", outcome)
                        .param("skillTags", writeJson(List.of(dims[0], dims[1])))
                        .param("verifiedBy", operatorUserId)
                        .update();
            }
        }
    }

    private long seedKnowledgePackage(JdbcClient jdbc, long companyId, long operatorUserId,
                                      Map<String, Long> positionIds) {
        Long existingDefault = findDefaultPackageId(jdbc, companyId);
        long packageId;
        if (existingDefault != null) {
            packageId = existingDefault;
        } else {
            Integer nextVersion = jdbc.sql("""
                            SELECT COALESCE(MAX(version_no), 0) + 1 FROM talent_svc.talent_kb_packages
                            WHERE company_id = :companyId
                            """)
                    .param("companyId", companyId).query(Integer.class).single();
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_kb_packages
                              (company_id, version_no, name, status, is_default, remark, created_by,
                               published_by, published_at)
                            VALUES (:companyId, :versionNo, :name, 'PUBLISHED', TRUE, :remark,
                                    :createdBy, :createdBy, now())
                            ON CONFLICT DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("versionNo", nextVersion)
                    .param("name", "国金证券识人与发展知识库（演示虚构标准 v1）")
                    .param("remark", "团队自编虚构演示知识标准，非国金证券内部制度；含五类完整种子知识")
                    .param("createdBy", operatorUserId)
                    .update();
            Long found = findDefaultPackageId(jdbc, companyId);
            if (found == null) {
                throw new IllegalStateException("默认已发布知识包种子写入失败");
            }
            packageId = found;
        }

        for (SeedKnowledgeCatalog.SeedItem item : SeedKnowledgeCatalog.items()) {
            Long positionId = item.positionCode() == null ? null : positionIds.get(item.positionCode());
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_kb_items
                              (package_id, company_id, item_code, kb_type, title, job_family, job_level,
                               position_id, dimension_code, content, structured, weight, enabled, vector_status)
                            VALUES (:packageId, :companyId, :itemCode, :kbType, :title,
                                    CAST(:jobFamily AS VARCHAR), CAST(:jobLevel AS VARCHAR),
                                    CAST(:positionId AS BIGINT), CAST(:dimensionCode AS VARCHAR), :content,
                                    CAST(:structuredJson AS jsonb), :weight, :enabled, 'PENDING')
                            ON CONFLICT DO NOTHING
                            """)
                    .param("packageId", packageId)
                    .param("companyId", companyId)
                    .param("itemCode", item.itemCode())
                    .param("kbType", item.kbType())
                    .param("title", item.title())
                    .param("jobFamily", item.jobFamily(), Types.VARCHAR)
                    .param("jobLevel", item.jobLevel(), Types.VARCHAR)
                    .param("positionId", positionId, Types.BIGINT)
                    .param("dimensionCode", item.dimensionCode(), Types.VARCHAR)
                    .param("content", item.content())
                    .param("structuredJson", writeJson(item.structured()))
                    .param("weight", item.weight() == null ? BigDecimal.ONE : item.weight(), Types.NUMERIC)
                    .param("enabled", item.enabled())
                    .update();
        }
        return packageId;
    }

    private long seedActiveRule(JdbcClient jdbc, long companyId, long operatorUserId,
                                String ruleSet, Map<String, Object> config) {
        Long activeId = findActiveRuleId(jdbc, companyId, ruleSet);
        if (activeId != null) {
            return activeId;
        }
        Integer nextVersion = jdbc.sql("""
                        SELECT COALESCE(MAX(version_no), 0) + 1 FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND rule_set = :ruleSet
                        """)
                .param("companyId", companyId).param("ruleSet", ruleSet).query(Integer.class).single();
        jdbc.sql("""
                        INSERT INTO talent_svc.talent_rule_configs
                          (company_id, rule_set, version_no, config_json, status, is_active,
                           created_by, published_by, published_at)
                        VALUES (:companyId, :ruleSet, :versionNo, CAST(:configJson AS jsonb), 'PUBLISHED', TRUE,
                                :createdBy, :createdBy, now())
                        ON CONFLICT DO NOTHING
                        """)
                .param("companyId", companyId)
                .param("ruleSet", ruleSet)
                .param("versionNo", nextVersion)
                .param("configJson", writeJson(config))
                .param("createdBy", operatorUserId)
                .update();
        Long insertedOrConcurrent = findActiveRuleId(jdbc, companyId, ruleSet);
        if (insertedOrConcurrent == null) {
            throw new IllegalStateException("active 规则配置种子写入失败: " + ruleSet);
        }
        return insertedOrConcurrent;
    }

    private Long findActiveRuleId(JdbcClient jdbc, long companyId, String ruleSet) {
        return jdbc.sql("""
                        SELECT id FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND rule_set = :ruleSet
                          AND status = 'PUBLISHED' AND is_active = TRUE
                        ORDER BY version_no DESC LIMIT 1
                        """)
                .param("companyId", companyId).param("ruleSet", ruleSet)
                .query(Long.class).optional().orElse(null);
    }

    private Long findDefaultPackageId(JdbcClient jdbc, long companyId) {
        return jdbc.sql("""
                        SELECT id FROM talent_svc.talent_kb_packages
                        WHERE company_id = :companyId AND is_default = TRUE AND status = 'PUBLISHED'
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("companyId", companyId).query(Long.class).optional().orElse(null);
    }

    private Long findIdByCode(JdbcClient jdbc, String table, String codeColumn, long companyId, String code) {
        String sql = "SELECT id FROM talent_svc." + table + " WHERE company_id = :companyId AND "
                + codeColumn + " = :code LIMIT 1";
        return jdbc.sql(sql).param("companyId", companyId).param("code", code)
                .query(Long.class).optional().orElse(null);
    }

    private Map<String, Long> queryIdMap(JdbcClient jdbc, String sql, long companyId) {
        Map<String, Long> map = new HashMap<>();
        jdbc.sql(sql).param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getString(2), rs.getLong(1)))
                .list().forEach(e -> map.put(e.getKey(), e.getValue()));
        return map;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("种子 JSON 序列化失败", ex);
        }
    }

    private static String[] skillDimensions(String family) {
        return switch (family) {
            case "投行" -> new String[]{"IB_FIN", "IB_STAR"};
            case "研究" -> new String[]{"RS_FRAME", "RS_MODEL"};
            case "财富管理" -> new String[]{"WM_KYC", "WM_ALLOC"};
            case "金融科技" -> new String[]{"FT_ARCH", "FT_BIZ"};
            case "风控合规" -> new String[]{"RC_RULE", "RC_RISK"};
            default -> new String[]{"HR_ORG", "HR_SERVICE"};
        };
    }

    private static String projectType(String family) {
        return switch (family) {
            case "投行" -> "IPO";
            case "研究" -> "RESEARCH";
            case "财富管理" -> "WEALTH";
            case "金融科技" -> "FINTECH";
            case "风控合规" -> "RISK";
            default -> "OTHER";
        };
    }

    private static String projectName(String family, int index) {
        String base = switch (family) {
            case "投行" -> "某高端制造企业 IPO 规范核查";
            case "研究" -> "新能源产业链年度景气跟踪研究";
            case "财富管理" -> "高净值客户多资产组合配置方案";
            case "金融科技" -> "分布式清算链路稳定性提升";
            case "风控合规" -> "模型风险指标压力测试与合规复核";
            default -> "组织人才盘点流程数字化支持";
        };
        return base + (index == 1 ? "一期" : "二期");
    }
}
