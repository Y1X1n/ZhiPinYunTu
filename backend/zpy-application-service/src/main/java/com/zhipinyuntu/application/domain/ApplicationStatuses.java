package com.zhipinyuntu.application.domain;

/**
 * 投递域枚举常量（英文大写，M1_CONTRACTS §6；中文文案由前端映射）。
 *
 * @author zhipinyuntu
 */
public final class ApplicationStatuses {

    // ---- applications.status ----
    public static final String SUBMITTED = "SUBMITTED";
    public static final String MATCHING = "MATCHING";
    public static final String TO_REVIEW = "TO_REVIEW";
    public static final String CHATTING = "CHATTING";
    public static final String INVITED = "INVITED";
    public static final String INTERVIEWING = "INTERVIEWING";
    public static final String INTERVIEW_DONE = "INTERVIEW_DONE";
    public static final String OFFER_SENT = "OFFER_SENT";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String DECLINED = "DECLINED";
    public static final String OFFER_EXPIRED = "OFFER_EXPIRED";
    public static final String REJECTED = "REJECTED";

    // ---- applications.match_status ----
    public static final String MATCH_PENDING = "PENDING";
    public static final String MATCH_RUNNING = "RUNNING";
    public static final String MATCH_DONE = "DONE";
    public static final String MATCH_FAILED = "FAILED";

    // ---- operator_type ----
    public static final String OPERATOR_USER = "USER";
    public static final String OPERATOR_HR = "HR";
    public static final String OPERATOR_SYSTEM = "SYSTEM";

    private ApplicationStatuses() {
    }
}
