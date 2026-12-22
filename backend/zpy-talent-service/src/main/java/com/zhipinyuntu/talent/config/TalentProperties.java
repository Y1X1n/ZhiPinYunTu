package com.zhipinyuntu.talent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "zpy.talent")
public class TalentProperties {

    private boolean offlineRuleMode = false;
    private String sampleDir = "";
    private boolean seedEnabled = true;
    private int maxImportRows = 20000;
    private long maxImportFileBytes = 10L * 1024 * 1024;
    private long maxAudioBytes = 5L * 1024 * 1024;

    public boolean isOfflineRuleMode() {
        return offlineRuleMode;
    }

    public void setOfflineRuleMode(boolean offlineRuleMode) {
        this.offlineRuleMode = offlineRuleMode;
    }

    public String getSampleDir() {
        return sampleDir;
    }

    public void setSampleDir(String sampleDir) {
        this.sampleDir = sampleDir;
    }

    public boolean isSeedEnabled() {
        return seedEnabled;
    }

    public void setSeedEnabled(boolean seedEnabled) {
        this.seedEnabled = seedEnabled;
    }

    public int getMaxImportRows() {
        return maxImportRows;
    }

    public void setMaxImportRows(int maxImportRows) {
        this.maxImportRows = maxImportRows;
    }

    public long getMaxImportFileBytes() {
        return maxImportFileBytes;
    }

    public void setMaxImportFileBytes(long maxImportFileBytes) {
        this.maxImportFileBytes = maxImportFileBytes;
    }

    public long getMaxAudioBytes() {
        return maxAudioBytes;
    }

    public void setMaxAudioBytes(long maxAudioBytes) {
        this.maxAudioBytes = maxAudioBytes;
    }
}
