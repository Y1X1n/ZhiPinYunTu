package com.zhipinyuntu.application.domain;

/**
 * 投递域枚举常量（英文大写，M1_CONTRACTS §6 / M2_CONTRACTS §0.3；中文文案由前端映射）。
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

    // ---- interview_invites.status（M2_CONTRACTS §0.3） ----
    /** 待确认。 */
    public static final String INVITE_PENDING = "PENDING";
    /** 已确认（待作答 / 作答中）。 */
    public static final String INVITE_CONFIRMED = "CONFIRMED";
    /** 已拒绝。 */
    public static final String INVITE_DECLINED = "DECLINED";
    /** 已完成。 */
    public static final String INVITE_COMPLETED = "COMPLETED";
    /** 已过期。 */
    public static final String INVITE_EXPIRED = "EXPIRED";
    /** 已撤回（HR 拒绝投递时同步撤回）。 */
    public static final String INVITE_WITHDRAWN = "WITHDRAWN";

    // ---- offers.status（M2_CONTRACTS §0.3；注意与 applications.status=OFFER_SENT 区分） ----
    /** 待接受。 */
    public static final String OFFER_STATUS_SENT = "SENT";
    /** 已接受。 */
    public static final String OFFER_STATUS_ACCEPTED = "ACCEPTED";
    /** 已拒绝。 */
    public static final String OFFER_STATUS_DECLINED = "DECLINED";
    /** 已过期。 */
    public static final String OFFER_STATUS_EXPIRED = "EXPIRED";

    // ---- interview_sessions.status（MongoDB，M2_CONTRACTS §1.2） ----
    /** 作答中。 */
    public static final String SESSION_IN_PROGRESS = "IN_PROGRESS";
    /** 已完成。 */
    public static final String SESSION_COMPLETED = "COMPLETED";
    /** 已过期。 */
    public static final String SESSION_EXPIRED = "EXPIRED";

    private ApplicationStatuses() {
    }
}
