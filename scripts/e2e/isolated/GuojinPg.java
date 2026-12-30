package com.zhipinyuntu.talent.inventory.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.coach.repository.*;
import com.zhipinyuntu.talent.coach.service.*;
import com.zhipinyuntu.talent.coach.client.CoachAiClient;
import com.zhipinyuntu.talent.coach.event.CoachEventPublisher;
import com.zhipinyuntu.talent.development.*;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.inventory.approval.*;
import com.zhipinyuntu.talent.inventory.importing.*;
import com.zhipinyuntu.talent.inventory.core.parser.*;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.stats.InventoryStatsCalculator;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.mockito.Mockito.*;

/** Run only via postgres.py. Real JDBC and transactions, with synthetic role, file and notification adapters. */
public final class GuojinPg {
    final JdbcClient db;
    final TransactionTemplate tx;
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final SampleWorkbookFactory factory = new SampleWorkbookFactory();
    final InventoryImportRepository imports;
    final InventoryImportService inventory;
    final InventoryApprovalFlowService approval;
    final DevPlanService plans;
    final DevWishService wishes;
    final DevEmployeeService employees;
    final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    final ThreadLocal<TalentContext> actor = new ThreadLocal<>();

    @SuppressWarnings("unchecked")
    GuojinPg(HikariDataSource ds) {
        db = JdbcClient.create(ds);
        var manager = new DataSourceTransactionManager(ds);
        tx = new TransactionTemplate(manager);
        var audit = new TalentAuditService(db,json);
        var publisher = mock(EventPublisher.class);
        when(guard.require(anyString())).thenAnswer(call -> actor.get());
        when(guard.requireSelfEmployee()).thenAnswer(call -> actor.get().employeeId());
        when(guard.currentContext()).thenAnswer(call -> actor.get());
        ObjectProvider<S3StorageClient> files = mock(ObjectProvider.class);
        var storage = mock(S3StorageClient.class);
        when(files.getIfAvailable()).thenReturn(storage);
        imports = new InventoryImportRepository(db,json);
        inventory = new InventoryImportService(imports,new InventoryParser(),factory,new InventoryRuleEngine(),
                new InventoryStatsCalculator(),guard,audit,manager,files,null,json);
        var repo = new InventoryApprovalRepository(db,json);
        approval = new InventoryApprovalFlowService(repo,guard,audit,publisher,json);
        var dev = new DevRepository(db);
        var properties = new TalentProperties();
        properties.setOfflineRuleMode(true);
        employees = new DevEmployeeService(dev,guard,new DevEvidenceGate(dev));
        wishes = new DevWishService(dev,guard,audit,new DevEvidenceGate(dev),manager);
        plans = new DevPlanService(dev,guard,audit,new DevEvidenceGate(dev),new DevActionGuard(),
                new DevOfflineGenerator(),properties,publisher,manager);
    }

    static void check(boolean ok,String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static void reject(int code, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected rejection "+code);
        } catch (BizException e) {
            if (e.getCode()!=code) throw e;
        }
    }

    void as(long id) {
        UserContext.set(new AuthUser(id,"SYNTHETIC"));
        actor.set(new TalentContext(id,2L,Set.of("SYNTHETIC"),Set.of(),true,List.of(),null));
    }

    long num(String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    static long id(Map<String,Object> data) {
        return ((Number)data.get("id")).longValue();
    }

    void seed() {
        db.sql("""
                INSERT INTO talent_svc.talent_kb_packages(company_id,version_no,name,created_by,status,is_default)
                VALUES(2,1,'模拟',1,'PUBLISHED',true)
                """).update();
        db.sql("""
                INSERT INTO talent_svc.talent_rule_configs(company_id,rule_set,version_no,config_json,created_by,status,is_active)
                VALUES(2,'INVENTORY',1,'{}',1,'PUBLISHED',true),(2,'DEV_GATE',1,'{}',1,'PUBLISHED',true)
                """).update();
        db.sql("""
                INSERT INTO talent_svc.talent_job_levels(company_id,job_family,level_code,level_name,level_rank)
                SELECT 2,'*','P'||n,'模拟等级'||n,n FROM generate_series(1,5) n
                """).update();
    }

    long newBatch() {
        as(101);
        return id(inventory.createBatch(Map.of("title","合成样包","scopeMode","COMPANY","periodLabel","2026H2")));
    }

    long normal() {
        long batch = newBatch();
        inventory.importSample(batch,"NORMAL_SEED",null);
        check(num("SELECT count(*) FROM talent_svc.talent_inventory_issues WHERE batch_id="+batch)==0,"seed issues");
        return batch;
    }

    void upload(long batch,byte[] bytes) {
        inventory.importMultipart(batch,List.of(new MockMultipartFile("file","sample.xlsx",
                InventoryImportService.XLSX_MIME,bytes)),null);
    }

    Map<String,Object> submit(long batch) {
        as(101);
        return tx.execute(s -> approval.submit(batch,Map.of()));
    }

    Map<String,Object> approve(long batch, Map<String,Object> submitted) {
        return tx.execute(s -> approval.approve(batch,Map.of("expectedVersion",submitted.get("version"),
                "submitSnapshotHash",submitted.get("submitSnapshotHash"))));
    }

    static <T> List<T> race(Supplier<T> left, Supplier<T> right) throws Exception {
        var gate = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<T> a = pool.submit(()->{ gate.await(5,TimeUnit.SECONDS); return left.get(); });
            Future<T> b = pool.submit(()->{ gate.await(5,TimeUnit.SECONDS); return right.get(); });
            return List.of(a.get(60,TimeUnit.SECONDS),b.get(60,TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
        }
    }

    void reportRecovery() throws Exception {
        as(101);
        when(guard.requireAny(any(String[].class))).thenAnswer(call -> actor.get());
        var repo = new CoachJdbcRepository(db);
        var docs = mock(CoachSessionDocRepository.class);
        var available = new java.util.concurrent.atomic.AtomicInteger(2);
        when(docs.findDoc(anyLong())).thenAnswer(call -> {
            int count = available.get();
            if (count < 0) return null;
            long id = call.getArgument(0);
            var turns = new ArrayList<Map<String,Object>>();
            for (int i=1; i<=count; i++) {
                turns.add(Map.of("sessionId",id,"turnNo",i,"text","合成问题"+i,"candidateText","合成回答"+i));
            }
            return Map.of("sessionId",id,"companyId",2L,"interviewerUserId",101L,"turnCount",count,"turns",turns);
        });
        var rules = new CoachRuleEngine();
        var audit = new TalentAuditService(db,json);
        var manager = tx.getTransactionManager();
        var internal = new CoachInternalService(repo,docs,rules,new CoachOfflineReportGenerator(rules),audit,json,manager);
        var props = new TalentProperties();
        props.setOfflineRuleMode(true);
        var service = new CoachService(guard,audit,props,repo,docs,mock(CoachAiClient.class),mock(S3StorageClient.class),
                mock(CoachEventPublisher.class), new CoachResumeSanitizer(), rules, internal,manager);
        long rule = db.sql("""
                INSERT INTO talent_svc.talent_rule_configs(company_id,rule_set,version_no,config_json,created_by,status)
                VALUES(2,'COACH_SCORE',1,'{}',1,'DRAFT') RETURNING id
                """).query(Long.class).single();
        check(repo.findPublishedScoreRule(2,rule)==null && repo.findRuleConfigJson(2,rule)!=null,"new vs legacy draft");
        check(repo.findRuleConfigJson(1,rule)==null && repo.findRuleConfigJson(2,1)==null,"rule scope");
        long scenario = db.sql("""
                INSERT INTO talent_svc.talent_coach_scenarios(company_id,code,name,scenario_type,job_family,kb_package_id,rule_config_id)
                VALUES(2,'RETRY','模拟','STAR_BEHAVIOR','模拟',1,:rule) RETURNING id
                """).param("rule",rule).query(Long.class).single();
        long sid = db.sql("""
                INSERT INTO talent_svc.talent_coach_sessions(company_id,interviewer_user_id,scenario_id,resume_source,
                    resume_snapshot,kb_package_id,rule_config_id,scenario_snapshot,candidate_persona_snapshot,mode,status,turn_count)
                VALUES(2,101,:scenario,'CUSTOM','{}',1,999999,'{}','{}','FREE','IN_PROGRESS',2) RETURNING id
                """).param("scenario",scenario).query(Long.class).single();
        check("REPORT_FAILED".equals(service.finish(sid,Map.of()).get("status")), "missing config makes finish retryable");
        db.sql("UPDATE talent_svc.talent_coach_sessions SET rule_config_id=:rule WHERE id=:sid")
                .param("rule",rule).param("sid",sid).update();
        check("COMPLETED".equals(service.retryReport(sid).get("status")), "legacy draft retry");
        long online = db.sql("""
                INSERT INTO talent_svc.talent_coach_sessions(company_id,interviewer_user_id,scenario_id,resume_source,
                    resume_snapshot,kb_package_id,rule_config_id,scenario_snapshot,candidate_persona_snapshot,mode,status,turn_count,
                    active_report_token,report_status)
                VALUES(2,101,:scenario,'CUSTOM','{}',1,999999,'{"lockedScoreRule":{"weights":{"COVERAGE":25},"sensitiveDeductionPerHit":2.5,"compliance":{"promiseDeductionPerHit":3.5}}}',
                    '{}','FREE','GENERATING_REPORT',2,'first','PENDING') RETURNING id
                """).param("scenario",scenario).query(Long.class).single();
        var input=internal.buildEvalInput(online,"first");
        check(!((Map<?,?>)input.get("scenarioSnapshot")).containsKey("lockedScoreRule"),"internal snapshot excluded");
        var legacy=(Map<?,?>)input.get("ruleConfigSnapshot");
        check(Integer.valueOf(2).equals(legacy.get("sensitiveDeductionPerHit")) &&
                Integer.valueOf(10).equals(legacy.get("promiseDeductionPerHit")),"legacy rates changed");
        var bad=json.valueToTree(Map.of("taskToken","first","status","DONE",
                "dimensionScores",List.of(Map.of("dimensionCode","COVERAGE","adjustedScore",101))));
        reject(10002,()->internal.applyReportResult(online,bad));
        check("REPORT_FAILED".equals(repo.findSessionGlobal(online).status()),"callback validation failure");
        check(repo.casRetryReport(online,"replacement")==1,"new task");
        check(Boolean.FALSE.equals(internal.applyReportResult(online,bad).get("applied")),"old task ignored");
        check("GENERATING_REPORT".equals(repo.findSessionGlobal(online).status()),"new task survives stale callback");
        check(internal.completeWithOfflineReport(online,"replacement"),"snapshot retry");
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE action='COACH_REPORT_FAILED'")==2,"failure audits");
        // A real create/finish/retry with local event and document adapters. Rule changes do not reprice it.
        props.setOfflineRuleMode(false);
        var events=mock(CoachEventPublisher.class);
        service=new CoachService(guard,audit,props,repo,docs,mock(CoachAiClient.class),mock(S3StorageClient.class),
                events,new CoachResumeSanitizer(),rules,internal,manager);
        Map<String,Object> weights=Map.of("COVERAGE"," 40 ","STAR_PROBE",15,"QUESTION_QUALITY","15",
                "ANCHOR_FEEDBACK",15,"ATTRACTION_COMPLIANCE","15");
        db.sql("UPDATE talent_svc.talent_rule_configs SET status='PUBLISHED',config_json=CAST(:cfg AS jsonb) WHERE id=:id")
            .param("cfg",json.writeValueAsString(Map.of("weights",weights,
                    "compliance",Map.of("promiseDeductionPerHit"," 7 ")))).param("id",rule).update();
        long created=id(service.createSession(Map.of("scenarioId",scenario,
                "customResumeSnapshot",Map.of("summary","合成对练资料")),"frozen-score-check"));
        db.sql("UPDATE talent_svc.talent_rule_configs SET config_json='{}',status='ARCHIVED' WHERE id=:id")
                .param("id",rule).update();
        service.startSession(created);
        for(int n=0;n<2;n++) check(repo.casApplyTurn(created,n,repo.findSessionGlobal(created).version(),false,null,"{}")==1,
                "synthetic turn");
        service.finish(created,Map.of());
        String first=repo.findSessionGlobal(created).activeReportToken();
        verify(events).publishCompleted(created,first);
        var invalid=json.createObjectNode().put("status","DONE").put("taskToken",first);
        invalid.putObject("report").put("summary","模拟");
        invalid.putArray("dimensionScores").addObject().put("dimensionCode","COVERAGE").put("adjustedScore",100).put("weight",25);
        reject(10002,()->internal.applyReportResult(created,invalid));
        check("REPORT_FAILED".equals(repo.findSessionGlobal(created).status()),"wrong weight retryable");
        service.retryReport(created);
        String next=repo.findSessionGlobal(created).activeReportToken();
        check(!first.equals(next),"retry reused original task");
        verify(events).publishCompleted(created,next);
        check(Boolean.FALSE.equals(internal.buildEvalInput(created,first).get("applied")),"old input while new pending");
        var fresh=internal.buildEvalInput(created,next);
        check(Integer.valueOf(7).equals(((Map<?,?>)fresh.get("ruleConfigSnapshot")).get("promiseDeductionPerHit")),
                "new normalized rate lost");
        check(Boolean.FALSE.equals(internal.applyReportResult(created,invalid).get("applied")),"stale error ignored");
        var good=json.createObjectNode().put("status","DONE").put("taskToken",next).put("overallScore",40);
        good.putObject("report").put("summary","模拟复盘");
        var scores=good.putArray("dimensionScores");
        for(String dim:weights.keySet()) {
            scores.addObject().put("dimensionCode",dim).put("weight",dim.equals("COVERAGE")?40:15)
                    .put("adjustedScore",dim.equals("COVERAGE")?100:0);
        }
        check(Boolean.TRUE.equals(internal.applyReportResult(created,good).get("applied")),"retry did not complete");
        check(Boolean.FALSE.equals(internal.applyReportResult(created,good).get("applied")),"repeated completion");
        var result=repo.findSessionGlobal(created);
        check("COMPLETED".equals(result.status()) && result.overallScore().compareTo(java.math.BigDecimal.valueOf(40))==0,
                "frozen score lost");
        check(Boolean.FALSE.equals(internal.buildEvalInput(created,first).get("applied")),"old input after new DONE");
        check(Boolean.FALSE.equals(internal.buildEvalInput(created,next).get("applied")),"completed task got input");
        check(result.ruleMetricsJson().contains("recomputedOverallScore") &&
                result.ruleMetricsJson().equals(repo.findSessionGlobal(created).ruleMetricsJson()),"final metrics overwritten");
        for(String action:List.of("FAILED","RETRY","COMPLETED")) {
            check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE target_id='"+created+
                    "' AND action='COACH_REPORT_"+action+"'")==1,"unique audit "+action);
        }
        System.out.println("PASS H1 old rates 2/10 and new nested 7, stale input before/after DONE leaves metrics unchanged");
        // A second session loses its callback. No external service or wall-clock wait is necessary.
        db.sql("UPDATE talent_svc.talent_rule_configs SET status='PUBLISHED',config_json=CAST(:cfg AS jsonb) WHERE id=:id")
                .param("cfg",json.writeValueAsString(Map.of("weights",weights))).param("id",rule).update();
        long stalled=id(service.createSession(Map.of("scenarioId",scenario,
                "customResumeSnapshot",Map.of("summary","模拟超时")),"delivery-recovery"));
        service.startSession(stalled);
        check(repo.casApplyTurn(stalled,0,repo.findSessionGlobal(stalled).version(),false,null,"{}")==1,"synthetic turn");
        check(repo.casApplyTurn(stalled,1,repo.findSessionGlobal(stalled).version(),true,"auto","{}")==1,"synthetic max");
        internal.recoverExpiredReports();
        check("GENERATING_REPORT".equals(repo.findSessionGlobal(stalled).status()),"premature timeout");
        db.sql("UPDATE talent_svc.talent_coach_sessions SET updated_at=now()-interval '16 minutes' WHERE id=:sid")
                .param("sid",stalled).update();
        race(()->{internal.recoverExpiredReports();return true;},()->{internal.recoverExpiredReports();return true;});
        check("REPORT_FAILED".equals(repo.findSessionGlobal(stalled).status()),"timeout was not retryable");
        service.retryReport(stalled);
        String retry=repo.findSessionGlobal(stalled).activeReportToken();
        internal.deliveryFailed(stalled,"auto");
        internal.recoverExpiredReports();
        check("GENERATING_REPORT".equals(repo.findSessionGlobal(stalled).status()),"previous error affected retry");
        internal.deliveryFailed(stalled,retry);
        internal.deliveryFailed(stalled,retry);
        check("REPORT_FAILED".equals(repo.findSessionGlobal(stalled).status()),"broker failure not recorded");
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE target_id='"+stalled+
                "' AND action='COACH_REPORT_FAILED'")==2,"duplicate timeout or failed-delivery audit");
        internal.deliveryFailed(created,next);
        check("COMPLETED".equals(repo.findSessionGlobal(created).status()),"late failure overwrote DONE");
        clearInvocations(docs); // Exclude create/start, which also load the interactive session view.
        // PG says two turns. A missing or truncated document must never yield an empty report.
        service.retryReport(stalled);
        String missing = repo.findSessionGlobal(stalled).activeReportToken();
        available.set(-1);
        reject(44006, () -> internal.buildEvalInput(stalled, missing));
        check("GENERATING_REPORT".equals(repo.findSessionGlobal(stalled).status()),"GET mutated task");
        internal.applyReportResult(stalled,json.valueToTree(Map.of("taskToken",missing,"status","FAILED")));
        available.set(1);
        props.setOfflineRuleMode(true);
        check("REPORT_FAILED".equals(service.retryReport(stalled).get("status")), "partial transcript scored");
        check(repo.findSessionGlobal(stalled).overallScore()==null,"score without evidence");
        available.set(2);
        check("COMPLETED".equals(service.retryReport(stalled).get("status")), "restored turns did not score");
        verify(docs,never()).findOrInitDoc(anyLong(),anyLong(),anyLong());
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE target_id='"+stalled+
                "' AND action='COACH_REPORT_COMPLETED'")==1,"transcript recovery completion audit");
        System.out.println("PASS H1 missing/partial transcript rejected, no score, restored two turns and completed once");
        System.out.println("PASS H1 timeout race, fresh and retried tasks protected, failed-delivery audit once, DONE protected");
        System.out.println("PASS H1 created session with mixed weights, rule changed, bad callback, retry, stale ignored, DONE 40.0, unique audits");
        System.out.println("PASS H1 offline missing rule and invalid callback failed with audits, both retried, stale ignored");
    }

    void selfProject() throws Exception {
        long original=num("SELECT id FROM talent_svc.talent_employee_projects WHERE project_code='PRJ-1'");
        check(num("SELECT count(*) FROM talent_svc.talent_employee_projects WHERE id="+original+
                " AND start_date=DATE '2025-01-10' AND end_date=DATE '2025-11-20'")==1,"imported dates");
        long project=db.sql("""
                INSERT INTO talent_svc.talent_employee_projects(company_id,employee_id,project_code,project_name,project_type,
                      role_in_project,start_date,end_date,outcome_summary,skill_tags,source_type,verification_status)
                SELECT company_id,employee_id,'SELF-1',project_name,project_type,role_in_project,start_date,end_date,outcome_summary,skill_tags,
                    'SELF','UNVERIFIED' FROM talent_svc.talent_employee_projects WHERE id=:p RETURNING id
                """).param("p",original).query(Long.class).single();
        long employee=num("SELECT employee_id FROM talent_svc.talent_employee_projects WHERE id="+project);
        var dev=new DevRepository(db);
        check(dev.findVerifiedProjects(2,employee).stream().noneMatch(p->p.id()==project),"unverified not evidence");
        long batch=newBatch();
        try (var workbook=WorkbookFactory.create(new ByteArrayInputStream(factory.buildSampleXlsx("NORMAL_SEED")));
             var output=new ByteArrayOutputStream()) {
            workbook.getSheet("项目经历与历练表").getRow(1).getCell(1).setCellValue("SELF-1");
            workbook.write(output);
            upload(batch,output.toByteArray());
        }
        String master = "UPDATE talent_svc.talent_employee_projects SET ";
        String where = " WHERE id="+project;
        for (String change : List.of("start_date=DATE '2025-01-11'", "end_date=DATE '2025-11-21'", "end_date=NULL")) {
            db.sql(master+change+where).update();
            reject(45020,()->submit(batch));
            db.sql(master+"start_date=DATE '2025-01-10', end_date=DATE '2025-11-20'"+where).update();
        }
        var pending=submit(batch);
        check(dev.findVerifiedProjects(2,employee).stream().noneMatch(p->p.id()==project),"submission cannot verify");
        as(103);
        db.sql(master+"start_date=NULL"+where).update();
        reject(45020,()->approve(batch,pending));
        check(num("SELECT count(*) FROM talent_svc.talent_project_import_sources WHERE batch_id="+batch)==0,
                "rejected batch has no project sources");
        check(num("SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id="+batch)==0,
                "rejected batch has no evaluations");
        check(num("SELECT count(*) FROM talent_svc.talent_employee_projects"+where+
                " AND verification_status='UNVERIFIED' AND verified_by IS NULL AND start_date IS NULL")==1,
                "approval must not verify or overwrite changed project");
        db.sql(master+"start_date=DATE '2025-01-10'"+where).update();
        approve(batch,pending);
        check(dev.findVerifiedProjects(2,employee).stream().filter(p->p.id()==project && "SELF".equals(p.sourceType())).count()==1,
                "approved SELF reused");
        check(dev.approvedProjectSources(2,employee).get(project).equals(List.of(batch)),"development can read lineage");
        check(dev.approvedProjectSources(1,employee).isEmpty(),"lineage company scope");
        check(num("SELECT verified_by FROM talent_svc.talent_employee_projects WHERE id="+project)==103,"actual verifier");
        as(101);
        long covered=num("SELECT id FROM talent_svc.talent_positions WHERE position_code='IB-EXEC'");
        long pid=id(plans.createPlan(Map.of("employeeId",employee,"targetPositionId",covered),"date-evidence"));
        var projects=json.valueToTree(details(pid).get("evidenceSnapshot")).path("projects");
        int found=0;
        for(var item : projects) {
            if(item.path("projectId").asLong()!=project) continue;
            found++;
            check("SELF".equals(item.path("sourceType").asText())
                && item.path("approvedBatchIds").size()==1 && item.path("approvedBatchIds").get(0).asLong()==batch
                && "2025-01-10".equals(item.path("startDate").asText())
                && "2025-11-20".equals(item.path("endDate").asText()), "plan dates and approved lineage");
        }
        check(found==1,"expected one frozen self project");
        System.out.println("PASS H2 dates on insert, conflict and missing date rejected, locked recheck rolls back, plan snapshots dates and approvedBatchIds");
        System.out.println("PASS H2 SELF unverified, submit unchanged, approve verified same ID, development lineage and scope");
    }

    void approvals() throws Exception {
        long b = normal();
        var initial = submit(b);
        reject(45022,()->approve(b,initial));
        tx.execute(s -> approval.withdraw(b,Map.of("expectedVersion",initial.get("version"))));
        as(102);
        reject(45010,()->approve(b,initial));
        var current = submit(b);
        as(102);
        reject(40004,()->approve(b,initial));
        reject(45025,()->approve(b,Map.of("version",current.get("version"),"submitSnapshotHash","mismatch")));
        var results=race(()->{as(102);return approve(b,current);},()->{as(103);return approve(b,current);});
        check(results.stream().allMatch(r->"APPROVED".equals(r.get("status"))),"approval replay");
        check(num("SELECT count(*) FROM talent_svc.talent_inventory_approvals WHERE action='APPROVE' AND batch_id="+b)==1,"approve count");
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE action='INV_APPROVED' AND target_id='"+b+"'")==1,"audit count");
        check(num("SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id="+b)==120,"evaluation count");
        check(num("SELECT count(DISTINCT employee_id) FROM talent_svc.talent_official_evaluations WHERE batch_id="+b)==120,"distinct count");
        check(num("SELECT count(*) FROM talent_svc.talent_inventory_approvals p JOIN talent_svc.talent_audit_events a "
                +"ON a.company_id=p.company_id AND a.target_id=p.batch_id::text AND a.actor_user_id=p.operator_id "
                +"WHERE a.action='INV_APPROVED' AND a.target_type='INVENTORY_BATCH' AND p.action='APPROVE' AND p.batch_id="+b)==1,
                "approval audit operator mismatch");
        long projects = num("SELECT count(*) FROM talent_svc.talent_employee_projects");
        check(projects>0 && num("SELECT count(*) FROM talent_svc.talent_project_import_sources")==projects,"project source count");
        actor.set(new TalentContext(104,2,Set.of(),Set.of(),false,List.of(1L),null));
        reject(20003,()->approve(b,current));
        System.out.println("PASS E04 double approval 2 responses, 1 approval, 1 audit, 120 unique evaluations; self, withdrawal, stale, hash, scope rejected");

        long second = normal();
        var pending = submit(second);
        as(103);
        db.sql("""
                CREATE FUNCTION public.gj_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'gj intentional audit failure'; END; $$
                """).update();
        db.sql("""
                CREATE TRIGGER gj_failure BEFORE INSERT ON talent_svc.talent_audit_events
                FOR EACH ROW WHEN (NEW.action='INV_APPROVED') EXECUTE FUNCTION public.gj_fail_audit()
                """).update();
        try {
            approve(second,pending);
            throw new AssertionError("audit failure did not fire");
        } catch (org.springframework.dao.DataAccessException e) {
            check(e.getMostSpecificCause().getMessage().contains("gj intentional audit failure"),"unexpected database error");
        }
        check(num("SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id="+second)==0,"partial rows");
        check(num("SELECT count(*) FROM talent_svc.talent_inventory_approvals WHERE action='APPROVE' AND batch_id="+second)==0,"partial approval");
        check(num("SELECT count(*) FROM talent_svc.talent_project_import_sources WHERE batch_id="+second)==0,"partial lineage");
        check("PENDING_APPROVAL".equals(imports.findBatch(2,second).get("status")),"batch state after rollback");
        db.sql("DROP TRIGGER gj_failure ON talent_svc.talent_audit_events").update();
        approve(second,pending);
        check(num("SELECT count(*) FROM talent_svc.talent_employee_projects")==projects,"project duplication");
        check(num("SELECT count(*) FROM talent_svc.talent_project_import_sources")==2*projects,"lineage missing");
        check(num("SELECT count(*) FROM (SELECT project_id FROM talent_svc.talent_project_import_sources "
                +"GROUP BY project_id HAVING count(DISTINCT batch_id)=2) sources")==projects,"not two batches per project");
        long changed=newBatch();
        try (var workbook=WorkbookFactory.create(new ByteArrayInputStream(factory.buildSampleXlsx("NORMAL_SEED")));
             var output=new ByteArrayOutputStream()) {
            workbook.getSheet("项目经历与历练表").getRow(1).getCell(2).setCellValue("不同的模拟项目名称");
            workbook.write(output);
            upload(changed,output.toByteArray());
        }
        reject(45020,()->submit(changed));
        check(num("SELECT count(*) FROM talent_svc.talent_employee_projects WHERE project_name='不同的模拟项目名称'")==0,"project overwritten");
        System.out.println("PASS E04/E05 rollback at audit, retry, two approved sources per project, changed project rejected; projects="+projects);
    }

    void edgeGroups() throws Exception {
        // Repeat one employee number across IB and another org. Never expose the other org's row IDs.
        long ib=num("SELECT id FROM talent_svc.talent_orgs WHERE org_code='IB'");
        long other=num("SELECT id FROM talent_svc.talent_orgs WHERE org_code='RS'");
        var department=new TalentContext(104,2,Set.of(),Set.of(),false,List.of(ib),null);
        for (String mode : List.of("unique","ambiguous","missing")) {
            long batch=newBatch();
            try (var book=WorkbookFactory.create(new ByteArrayInputStream(factory.buildSampleXlsx("NORMAL_SEED")));
                 var buf=new ByteArrayOutputStream()) {
                var projects=book.getSheet("项目经历与历练表");
                var roster=book.getSheet("员工底表");
                String no="missing".equals(mode) ? "NO-ROSTER" : "GJ0001";
                if ("ambiguous".equals(mode)) roster.getRow(36).getCell(0).setCellValue(no);
                for(int i=1;i<=2;i++) {
                    projects.getRow(i).getCell(0).setCellValue(no);
                    projects.getRow(i).getCell(1).setCellValue("DUP-PROJECT");
                }
                book.write(buf);
                upload(batch,buf.toByteArray());
            }
            String filter=" FROM talent_svc.talent_inventory_issues WHERE rule_code='R02_DUPLICATE_KEY' AND batch_id="+batch+
                    " AND sheet_name='项目经历与历练表'";
            check(num("SELECT count(*)"+filter)==2,mode+" two project issues");
            long issue=num("SELECT min(id)"+filter);
            boolean unique="unique".equals(mode);
            check(num("SELECT count(*)"+filter+(unique?" AND org_id="+ib:" AND org_id IS NULL"))==2,mode+" attribution");
            check(((Number)inventory.relatedRows(batch,issue,1,1,50).get("total")).longValue()==2,mode+" company view");
            actor.set(department);
            if(unique) check(((Number)inventory.relatedRows(batch,issue,1,1,50).get("total")).longValue()==2,"IB project pair");
            else reject(45001,()->inventory.relatedRows(batch,issue,1,1,50));
            actor.set(new TalentContext(105,2,Set.of(),Set.of(),false,List.of(other),null));
            reject(45001,()->inventory.relatedRows(batch,issue,1,1,50));
        }
        System.out.println("PASS L6 project groups with unique, conflicting and absent roster departments");
        for(int size:List.of(49,50,51)) {
            long batch=newBatch();
            try(var book=WorkbookFactory.create(new ByteArrayInputStream(factory.buildSampleXlsx("NORMAL_SEED")));
                var buf=new ByteArrayOutputStream()) {
                var sheet=book.getSheet("员工底表");
                for(int i=1;i<=size;i++) sheet.getRow(i).getCell(0).setCellValue("ONE");
                book.write(buf);
                upload(batch,buf.toByteArray());
            }
            String group=" FROM talent_svc.talent_inventory_issues WHERE rule_code='R02_DUPLICATE_KEY' AND batch_id="+batch;
            check(num("SELECT count(*)"+group)==size,"R02 count");
            check(num("SELECT sum(jsonb_array_length(related_row_ids))"+group)==(size>50?0:size*size),"inline size");
            long issue=num("SELECT min(id)"+group+" AND org_id="+ib);
            long outside=num("SELECT min(id)"+group+" AND org_id="+other);
            check(((Number)inventory.relatedRows(batch,issue,1,1,50).get("total")).longValue()==size,"full scope size");
            actor.set(department);
            var visible=inventory.relatedRows(batch,issue,1,1,50);
            check(((Number)visible.get("total")).intValue()==35,"department result");
            var items=inventory.issues(batch,Map.of("ruleCode","R02_DUPLICATE_KEY"),1,100).items();
            check(items.size()==35 && items.stream().allMatch(i->i.get("relatedCount")==null &&
                    Boolean.TRUE.equals(i.get("relatedTruncated")) && ((List<?>)i.get("relatedRowIds")).isEmpty()),"inline scope");
            reject(45001,()->inventory.relatedRows(batch,outside,1,1,50));
            as(101);
            org.springframework.test.util.ReflectionTestUtils.setField(inventory,"pauseDuplicateGroups",true);
            try {
                if(size==51) {
                    reject(45020,()->inventory.validateBatch(batch,null));
                    check(num("SELECT count(*)"+group)==51,"rollback lost original large group");
                } else {
                    inventory.validateBatch(batch,null);
                    check(num("SELECT count(*)"+group+" AND group_staging_id IS NULL")==size,"legacy fallback");
                    issue=num("SELECT min(id)"+group);
                }
            } finally {
                org.springframework.test.util.ReflectionTestUtils.setField(inventory,"pauseDuplicateGroups",false);
            }
            check(((Number)inventory.relatedRows(batch,issue,1,1,50).get("total")).longValue()==size,"fallback read");
        }
        long batch=newBatch();
        try(var book=WorkbookFactory.create(new ByteArrayInputStream(factory.buildSampleXlsx("NORMAL_SEED")));
            var buf=new ByteArrayOutputStream()){
            var sheet=book.getSheet("员工底表");
            sheet.getRow(120).getCell(0).setBlank();
            sheet.getRow(119).getCell(0).setCellValue(sheet.getRow(1).getCell(0).getStringCellValue());
            book.write(buf);
            upload(batch,buf.toByteArray());
        }
        var raw=inventory.stats(batch,"RAW");
        var preview=inventory.stats(batch,"DEDUP_PREVIEW");
        check(((Number)raw.get("headcount")).intValue()==120 && ((Number)raw.get("nineBoxDenominator")).intValue()==119
            && ((Number)preview.get("headcount")).intValue()==118,"120/119/118");
        check(inventory.stats(batch,"RAW").equals(raw),"preview changed raw stats");
        System.out.println("PASS E01/E02/F03 sizes 49/50/51, 35 visible IB rows, hidden counts, old array read, large group rollback, RAW 120/119 and preview 118");
    }

    static void put(Sheet sheet,int row,String... values) {
        var dest=sheet.createRow(row);
        for (int i=0;i<values.length;i++) dest.createCell(i).setCellValue(values[i]);
    }
    static byte[] xlsx(int n,boolean duplicate) throws Exception {
        try (var file=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            var emp=file.createSheet("员工底表");
            put(emp,0,"工号","姓名","部门编码","岗位编码","职级","绩效等级","潜力等级","现职级任职月数");
            for (int i=0;i<n;i++) put(emp,i+1,duplicate?"Ex":"E"+i,"合成员工"+i,"IB","IB-"+(i%200),
                "P1","B","MEDIUM","18");
            if (!duplicate) {
                var positions=file.createSheet("岗位编制与人数上报表");
                put(positions,0,"部门编码","岗位编码","是否关键岗位","核定编制人数","上报在岗人数","最低后备人数要求");
                for (int i=0;i<200;i++) put(positions,i+1,"IB","IB-"+i,"是","10","10","2");
                var reserve=file.createSheet("关键岗位后备推荐表");
                put(reserve,0,"岗位编码","后备员工工号","上岗准备度","提名人角色");
                for (int i=0;i<500;i++) put(reserve,i+1,"IB-"+((i+1)%200),"E"+i,"READY_NOW","BIZ");
            }
            file.write(bytes);
            return bytes.toByteArray();
        }
    }

    void self(long employee) {
        UserContext.set(new AuthUser(900+employee,"SYNTHETIC"));
        actor.set(new TalentContext(900+employee,2L,Set.of(),Set.of(),false,List.of(),employee));
    }

    @SuppressWarnings("unchecked")
    Map<String,Object> details(long plan) {
        as(101);
        return (Map<String,Object>)plans.getPlanView(plan);
    }

    void development() throws Exception {
        long covered=num("SELECT id FROM talent_svc.talent_positions WHERE position_code='IB-EXEC'");
        imports.ensureSamplePosition(2,"EMPTY","模拟无胜任标准岗位","IB","模拟无标准",false,0);
        long empty=num("SELECT id FROM talent_svc.talent_positions WHERE position_code='EMPTY'");
        for(var item:com.zhipinyuntu.talent.orgmember.seed.SeedKnowledgeCatalog.items()) {
            boolean standard="COMPETENCY".equals(item.kbType()) && "投行".equals(item.jobFamily());
            if(!standard && !"DEV_MEASURE".equals(item.kbType())) continue;
            db.sql("""
                INSERT INTO talent_svc.talent_kb_items(package_id,company_id,item_code,kb_type,title,job_family,
                    position_id,dimension_code,content,structured)
                VALUES(1,2,:code,:type,:title,:family,:pos,:dim,:content,CAST(:data AS jsonb))
                """).param("code",item.itemCode()).param("type",item.kbType()).param("title",item.title())
                    .param("family",item.jobFamily()).param("pos",standard?covered:null).param("dim",item.dimensionCode())
                    .param("content",item.content()).param("data",json.writeValueAsString(item.structured())).update();
        }
        // Use the approved cohort for people with evaluation history. Create two new employees without it.
        long[] people=new long[4];
        people[3]=num("SELECT min(employee_id) FROM talent_svc.talent_employee_projects");
        people[2]=num("SELECT min(id) FROM talent_svc.talent_employees WHERE id NOT IN (SELECT employee_id FROM talent_svc.talent_employee_projects)");
        for(int i=0;i<2;i++){
            people[i]=db.sql("""
                INSERT INTO talent_svc.talent_employees(company_id,employee_no,display_name,org_id,position_id,job_family,job_level)
                SELECT 2,:code,'合成员工',org_id,id,'投行','P1' FROM talent_svc.talent_positions WHERE position_code='IB-EXEC'
                RETURNING id
                """).param("code","NEW-"+i).query(Long.class).single();
        }
        db.sql("""
            INSERT INTO talent_svc.talent_employee_projects(company_id,employee_id,project_code,project_name,role_in_project,source_type)
            VALUES(2,:employee,'ONE','模拟项目','模拟成员','MANAGER')
            """).param("employee",people[1]).update();

        long sufficient=0,partial=0;
        int insufficient=0,mid=0,high=0;
        for(int i=0;i<4;i++){
            long employee=people[i];
            for(int w=0;w<=1;w++){
                if(w==1) {
                    self(employee);
                    wishes.submitMyWish(Map.of("targetDirection","项目复盘与业务能力提升","rotationScope","LOCAL_ONLY",
                            "preferredActions",List.of("TRAINING"),"validUntil",java.time.LocalDate.now().plusDays(60).toString()));
                }
                for(int c=0;c<=1;c++){
                    as(101);
                    long target=c==0?empty:covered;
                    var result=plans.createPlan(Map.of("employeeId",employee,"targetPositionId",target),"fixture-"+i+"-"+w+"-"+c);
                    long pid=id(result);
                    var plan=details(pid);
                    String expected=(i<2 || w==0)?"INSUFFICIENT":(i==3 && c==1)?"SUFFICIENT":"PARTIAL";
                    check(expected.equals(plan.get("evidenceLevel")),"wrong evidence level "+i+"/"+w+"/"+c);
                    check("DONE".equals(plan.get("generationStatus")),"offline plan did not complete");
                    if ("INSUFFICIENT".equals(expected)) {
                        insufficient++;
                        check("NEED_MORE_EVIDENCE".equals(plan.get("status")),"missing guide");
                        reject(46004,()->plans.confirmPlan(pid,Map.of("expectedVersion",plan.get("version"))));
                    } else {
                        check("DRAFT".equals(plan.get("status")),"no actionable draft");
                        var draft=json.valueToTree(plan.get("currentDraft"));
                        check(!draft.findValues("actionKey").isEmpty(),"empty generated actions");
                        if("SUFFICIENT".equals(expected)){high++;sufficient=pid;}
                        else {
                            mid++;
                            check(draft.findValues("evidenceLevel").stream().noneMatch(x->"HIGH".equals(x.asText())),"strength cap");
                            partial=pid;
                        }
                    }
                }
            }
        }
        check(insufficient==12 && mid==3 && high==1,"matrix totals");
        System.out.println("PASS D03 real offline generation, 16 combinations: 12 insufficient rejected, 3 partial, 1 sufficient");

        final long pid=sufficient;
        var base=details(pid);
        var original=base.get("currentDraft");
        var bad=json.valueToTree(original);
        var refs=(com.fasterxml.jackson.databind.node.ArrayNode)bad.findValue("evidenceRefs");
        refs.removeAll().addObject().put("type","EVAL").put("id","EVAL:999999").put("label","模拟越界标签");
        var invalid=json.convertValue(bad,Map.class);
        var saved=plans.saveDraft(pid,Map.of("currentDraft",invalid,"expectedVersion",base.get("version")));
        check(!((List<?>)saved.get("issues")).isEmpty(),"invalid reference not flagged");
        var dirty=details(pid);
        reject(10002,()->plans.confirmPlan(pid,Map.of("expectedVersion",dirty.get("version"))));
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE action='DEV_PLAN_CONFIRM' AND target_id='"+pid+"'")==0,
                "invalid confirmation audit");
        Supplier<Boolean> edit=()->{
            as(101);
            try {
                plans.saveDraft(pid,Map.of("currentDraft",original,"expectedVersion",dirty.get("version")));
                return true;
            } catch(BizException e) {
                if(e.getCode()==40004)return false;
                throw e;
            }
        };
        check(Collections.frequency(race(edit,edit),true)==1,"concurrent draft conflict");
        self(people[3]);
        reject(46005,()->plans.getPlanView(pid));
        var clean=details(pid);
        String countRevs="SELECT count(*) FROM talent_svc.talent_dev_plan_revisions WHERE plan_id="+pid;
        long revisions=num(countRevs);
        plans.confirmPlan(pid,Map.of("expectedVersion",clean.get("version"),"shareWithEmployee",true));
        check(num(countRevs)==revisions,"confirm without edit added a revision");
        var confirmed=details(pid);
        check("CONFIRMED".equals(confirmed.get("status")),"confirmation failed");
        check(json.valueToTree(confirmed.get("aiDraft")).equals(json.valueToTree(base.get("aiDraft"))),"AI original changed");
        self(people[2]);
        reject(20003,()->plans.getPlanView(pid));
        self(people[3]);
        var view=json.valueToTree(plans.getPlanView(pid));
        check(view.path("currentDraft").isObject() && !view.hasNonNull("guardReport"),"shared detail");
        String exported=new String(plans.exportMarkdown(pid),java.nio.charset.StandardCharsets.UTF_8);
        for(String label:List.of("EVAL:","PROJECT:","WISH:","模拟越界标签")){
            check(!view.toString().contains(label) && !exported.contains(label),"untrimmed shared content");
        }
        // Shift the frozen evaluations out of the latest-three window using normal approvals.
        for(int i=0;i<3;i++) {
            long extra=normal();
            var submitted=submit(extra);
            as(102);
            approve(extra,submitted);
        }
        var responses=new LinkedHashMap<String,Object>();
        var frozen=details(pid);
        responses.put("/talent/dev/plans/"+pid,frozen);
        responses.put("/talent/dev/employees/"+people[3],employees.getEmployeeDetail(people[3],covered));
        var evaluations=json.valueToTree(frozen.get("evidenceSnapshot")).path("officialEvaluations");
        check(evaluations.size()==2,"two original approval sources");
        for (var evaluation:evaluations) {
            long batch=evaluation.path("batchId").asLong();
            var path="/talent/inventory/batches/"+batch;
            responses.put(path,inventory.getBatchDetail(batch));
            responses.put(path+"/approvals",approval.listApprovals(batch));
        }
        // The launching process consumes the synthetic DTOs in memory and retains assertions only.
        System.out.println("GJ_DTO "+json.writeValueAsString(Map.of("responses",responses,
                "ids",Map.of("planId",pid,"employeeId",people[3],"companyId",2,
                    "wishId",frozen.get("wishId"),"batchId",evaluations.get(0).path("batchId").asLong(),
                    "revision",evaluations.get(0).path("batchRevision").asInt()))));
        final long onlyNotes=partial;
        var draft=details(onlyNotes);
        var blank=Map.of("stages",List.of());
        reject(46006,()->plans.confirmPlan(onlyNotes,Map.of("currentDraft",blank,"expectedVersion",draft.get("version"))));
        plans.confirmPlan(onlyNotes,Map.of("currentDraft",blank,"expectedVersion",draft.get("version"),
                "managerSummary","记录下一次复盘要点"));
        System.out.println("PASS D01/D03/D04 invalid ref, two writers, one conflict, confirmed unchanged original, self and unrelated views, export, summary-only");
    }

    void followup() throws Exception {
        as(101);
        var due = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1).toString();
        long employee=num("SELECT min(id) FROM talent_svc.talent_employees");
        long plan=db.sql("""
                INSERT INTO talent_svc.talent_dev_plans
                (company_id,employee_id,plan_no,version_no,kb_package_id,rule_config_id,status,
                 generation_status,evidence_level,evidence_snapshot,current_draft_json,confirmed_at,confirmed_by,created_by)
                VALUES(2,:employee,'follow',1,1,2,'CONFIRMED','DONE','PARTIAL','{}',
                 '{"stages":[{"stage":"SHORT_TERM","actions":[{"actionKey":"a","title":"复盘"},{"actionKey":"b","title":"讨论"}]}]}',
                 now(),101,101) RETURNING id
                """).param("employee",employee).query(Long.class).single();
        db.sql("""
                INSERT INTO talent_svc.talent_dev_plan_revisions(company_id,plan_id,revision,draft_snapshot)
                SELECT 2,id,1,current_draft_json FROM talent_svc.talent_dev_plans WHERE id=:p
                """).param("p",plan).update();
        plans.addCommunication(plan,Map.of("managerSummary","原有的计划沟通"));
        Map<String,Object> reply = Map.of("actionKey","a","employeeFeedback","需要协助","clientEventId","self-1");
        actor.set(new TalentContext(201,2,Set.of(),Set.of(),false,List.of(),employee));
        reject(46005,()->plans.addCommunication(plan,reply));
        db.sql("UPDATE talent_svc.talent_dev_plans SET shared_with_employee=true WHERE id=:p").param("p",plan).update();
        reject(10002,()->plans.addCommunication(plan,Map.of("actionKey","a","employeeFeedback","　 ",
                "clientEventId","empty","confirmedRevision",1)));
        as(101);
        var first=Map.<String,Object>of("clientEventId","block","confirmedRevision",1,"actionKey","a",
                "actionStatus","BLOCKED","ownerRole","MANAGER","managerSummary","缺少材料","nextReviewDate",due);
        var same=race(()->{as(101);return plans.addCommunication(plan,first);},
                ()->{as(101);return plans.addCommunication(plan,first);});
        long anchor=id(same.get(0));
        org.springframework.test.util.ReflectionTestUtils.setField(plans,"pauseActionFollowUp",true);
        try {
            check(id(plans.addCommunication(plan,first))==anchor,"replay should remain available");
            var paused=new HashMap<>(first);
            paused.put("clientEventId","paused");
            paused.put("previousManagerEventId",anchor);
            reject(46004,()->plans.addCommunication(plan,paused));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(plans,"pauseActionFollowUp",false);
        }
        check(id(same.get(1))==anchor,"duplicate event");
        var modified=new HashMap<>(first);
        modified.put("nextReviewDate","2099-01-01");
        reject(40004,()->plans.addCommunication(plan,modified));
        var missing=new HashMap<>(first);
        missing.put("actionKey","no-such-key");
        reject(10002,()->plans.addCommunication(plan,missing));
        java.util.function.Function<String,Long> finish=(event)->{
            as(101);
            try {
                return id(plans.addCommunication(plan,Map.of("clientEventId",event,"confirmedRevision",1,
                        "actionKey","a","previousManagerEventId",anchor,"actionStatus","DONE","ownerRole","EMPLOYEE",
                        "managerSummary","已复查","reviewResult","清单已核验")));
            } catch (BizException e) {
                if(e.getCode()!=40004) throw e;
                return -1L;
            }
        };
        var finishes=race(()->finish.apply("finish-1"),()->finish.apply("finish-2"));
        check(finishes.stream().filter(x->x<0).count()==1,"manager updates lost");
        long latest=Collections.max(finishes);
        var reopen=new HashMap<>(first);
        reopen.put("clientEventId","reopen");
        reopen.put("previousManagerEventId",latest);
        reopen.put("managerSummary","新增验收项，重新核验材料");
        reopen.remove("nextReviewDate");
        reject(10002,()->plans.addCommunication(plan,reopen));
        reopen.put("nextReviewDate",due);
        plans.addCommunication(plan,reopen);
        actor.set(new TalentContext(201,2,Set.of(),Set.of(),false,List.of(),employee));
        var attempt=new HashMap<>(reply);
        attempt.put("actionStatus","DONE");
        reject(20003,()->plans.addCommunication(plan,attempt));
        plans.addCommunication(plan,reply);
        check(num("SELECT count(*) FROM talent_svc.talent_dev_communications WHERE plan_id="+plan)==5,"history");
        check(num("SELECT count(*) FROM talent_svc.talent_audit_events WHERE action='DEV_COMM_ADD' AND target_id='"+plan+"'")==5,"audit");
        check(num("SELECT count(*) FROM talent_svc.talent_dev_plans p JOIN talent_svc.talent_dev_plan_revisions r "
                +"ON r.plan_id=p.id WHERE p.id="+plan+" AND r.draft_snapshot=p.current_draft_json")==1,"draft changed");
        System.out.println("PASS G01/G02 legacy + same-event race + conflicting completions + reopen + employee feedback: 5 rows, 5 audits, immutable draft");
    }

    @SuppressWarnings("unchecked")
    void benchmark() throws Exception {
        as(101);
        for(int i=0;i<200;i++) imports.ensureSamplePosition(2,"IB-"+i,"模拟岗"+i,"IB","投行",true,2);
        byte[] template=xlsx(2000,false);
        var times=new ArrayList<Long>();
        System.out.println("E03 sha256="+HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(template))
                +" bytes="+template.length+" rows=2000/200/500; file and identity adapters mocked, no transport");
        var mem=java.lang.management.ManagementFactory.getMemoryMXBean();
        var peak=new java.util.concurrent.atomic.AtomicLong();
        var samples=Executors.newSingleThreadScheduledExecutor();
        samples.scheduleAtFixedRate(()->peak.accumulateAndGet(mem.getHeapMemoryUsage().getUsed(),Math::max),
                0,25,TimeUnit.MILLISECONDS);
        try {
            for(int i=0;i<23;i++) {
                long batch=newBatch();
                db.sql("SELECT pg_stat_statements_reset()").query(String.class).optional();
                long start=System.nanoTime();
                upload(batch,template);
                var stats=inventory.stats(batch,"RAW");
                long ms=(System.nanoTime()-start)/1_000_000;
                var timing=db.sql("""
                        SELECT coalesce(sum(calls),0)::bigint AS calls,
                        round(coalesce(sum(total_exec_time),0)::numeric,1) AS sqlms
                        FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname='gjtest')
                        """).query().singleRow();
                check(((Number)stats.get("headcount")).intValue()==2000 &&
                      ((Number)stats.get("nineBoxDenominator")).intValue()==2000,"invalid readback");
                check(num("SELECT count(*) FROM talent_svc.talent_inventory_issues WHERE batch_id="+batch)==0,"plain issues");
                check(num("SELECT count(*) FROM talent_svc.talent_inventory_staging_rows WHERE batch_id="+batch)==2700,"stored rows");
                if(i>=3) times.add(ms);
                System.out.println("E03 batch="+batch+" warmup="+(i<3)+" ms="+ms+" sqlCalls="+timing.get("calls")+" sqlMs="+timing.get("sqlms"));
            }
            Collections.sort(times);
            System.out.println("E03 measured="+times.size()+" p95Ms="+times.get(18)+" peakHeapMiB="+(peak.get()>>20));
            check(times.get(18)<=8000,"8s integration threshold");
            long batch=newBatch();
            long start=System.nanoTime();
            upload(batch,xlsx(20000,true));
            String query=" FROM talent_svc.talent_inventory_issues WHERE rule_code='R02_DUPLICATE_KEY' AND batch_id="+batch;
            check(num("SELECT count(*)"+query+" AND severity='BLOCKER'")==20000,"large group");
            check(num("SELECT count(DISTINCT staging_row_id)"+query)==20000,"one issue per source row");
            check(num("SELECT sum(jsonb_array_length(related_row_ids))"+query)==0,"unbounded arrays");
            check(num("SELECT count(DISTINCT group_staging_id)"+query)==1,"group partition");
            long issue=num("SELECT min(id)"+query);
            long last=0;
            for(int page=1;page<=200;page++) {
                var result=inventory.relatedRows(batch,issue,1,page,100);
                var rows=(List<Map<String,Object>>)result.get("items");
                check(rows.size()==100 && ((Number)result.get("total")).intValue()==20000,"page size");
                for(var row:rows) {
                    long next=((Number)row.get("stagingRowId")).longValue();
                    check(next>last,"page ordering");
                    last=next;
                }
            }
            reject(40004,()->inventory.relatedRows(batch,issue,2,1,100));
            long tooMany=newBatch();
            byte[] excess=xlsx(20001,true);
            reject(45006,()->upload(tooMany,excess));
            check(num("SELECT count(*) FROM talent_svc.talent_inventory_staging_rows WHERE batch_id="+tooMany)==0,"oversize residue");
            System.out.println("PASS E01/E02 20000 R02 / 0 inline IDs / 200 ordered pages, oversized rollback 45006, totalMs="
                    +((System.nanoTime()-start)/1_000_000)+" peakHeapMiB="+(peak.get()>>20));
        } finally {
            samples.shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        HikariConfig cfg=new HikariConfig();
        cfg.setJdbcUrl("jdbc:postgresql://127.0.0.1:5432/gjtest");
        cfg.setUsername("postgres");
        cfg.setMaximumPoolSize(6);
        try (var ds=new HikariDataSource(cfg)) {
            JdbcClient.create(ds).sql("SELECT marker FROM public.gj_disposable_fixture").query(Integer.class).list();
            Flyway.configure().dataSource(ds).schemas("user_svc").locations("classpath:users").load().migrate();
            var fw=Flyway.configure().dataSource(ds).schemas("talent_svc").locations("classpath:db/migration").load();
            check(fw.migrate().migrationsExecuted==6,"expected six fresh migrations");
            fw.validate();
            System.out.println("PASS Flyway V1 to V6 on blank PostgreSQL");
            var probe=new GuojinPg(ds);
            probe.seed();
            probe.reportRecovery();
            probe.approvals();
            probe.followup();
            probe.development();
            probe.edgeGroups();
            probe.selfProject();
            if(Arrays.asList(args).contains("--bench")) probe.benchmark();
        }
    }
}
