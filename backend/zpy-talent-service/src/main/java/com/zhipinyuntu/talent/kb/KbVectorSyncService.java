package com.zhipinyuntu.talent.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.talent.kb.client.KbAiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识向量同步服务。事务内只登记 afterCommit 回调；AI HTTP 调用发生在事务提交之后，不占用数据库事务连接。
 */
@Service
public class KbVectorSyncService {

    private static final Logger log = LoggerFactory.getLogger(KbVectorSyncService.class);
    private static final int BATCH_SIZE = 64;

    private final KbRepository repository;
    private final KbAiClient aiClient;

    public KbVectorSyncService(KbRepository repository, KbAiClient aiClient) {
        this.repository = repository;
        this.aiClient = aiClient;
    }

    public void syncAfterCommit(long companyId, long packageId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runQuietly(companyId, packageId);
                }
            });
        } else {
            runQuietly(companyId, packageId);
        }
    }

    public void runQuietly(long companyId, long packageId) {
        try {
            syncPackageNow(companyId, packageId);
        } catch (Exception ex) {
            log.warn("知识包向量后台同步异常 packageId={} type={}", packageId, ex.getClass().getSimpleName());
        }
    }

    /**
     * 非事务方法：读取 enabled 条目 -> 调 AI embed -> 按真实结果更新 SYNCED/FAILED，绝不谎报成功。
     */
    public Map<String, Object> syncPackageNow(long companyId, long packageId) {
        List<KbRepository.ItemRow> items = repository.findItems(companyId, packageId, true);
        int synced = 0;
        int failed = 0;

        for (int from = 0; from < items.size(); from += BATCH_SIZE) {
            List<KbRepository.ItemRow> batch = items.subList(from, Math.min(items.size(), from + BATCH_SIZE));
            List<Long> ids = batch.stream().map(KbRepository.ItemRow::id).toList();
            List<Map<String, Object>> payloadItems = new ArrayList<>(batch.size());
            for (KbRepository.ItemRow item : batch) {
                String text = (item.title() == null ? "" : item.title()) + "\n"
                        + (item.content() == null ? "" : item.content());
                if (text.length() > 2000) {
                    text = text.substring(0, 2000);
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("itemId", item.id());
                entry.put("companyId", companyId);
                entry.put("itemCode", item.itemCode());
                entry.put("kbType", item.kbType());
                entry.put("jobFamily", item.jobFamily());
                entry.put("title", item.title());
                entry.put("text", text);
                payloadItems.add(entry);
            }

            boolean ok = false;
            try {
                JsonNode response = aiClient.embed(packageId, payloadItems);
                ok = response != null && response.path("upsertedCount").asInt(-1) >= batch.size();
            } catch (Exception ex) {
                log.warn("AI 向量同步失败 packageId={} batchSize={} reason={}",
                        packageId, batch.size(), ex.getMessage());
            }

            if (ok) {
                repository.updateItemVectorStatus(companyId, packageId, ids, "SYNCED");
                synced += batch.size();
            } else {
                repository.updateItemVectorStatus(companyId, packageId, ids, "FAILED");
                failed += batch.size();
            }
        }

        repository.markDisabledVectorSkipped(companyId, packageId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requested", true);
        result.put("packageId", packageId);
        result.put("itemCount", items.size());
        result.put("syncedCount", synced);
        result.put("failedCount", failed);
        result.put("vectorStatus", items.isEmpty() ? "EMPTY" : (failed == 0 ? "SYNCED" : "FAILED"));
        return result;
    }
}
