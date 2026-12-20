package com.zhipinyuntu.application.dto;

/**
 * 内部接口回写面试评估报告响应（M2_CONTRACTS §1.2：{@code {id, reportReady:true}}）。
 *
 * @author zhipinyuntu
 */
public record ReportPostResponse(long id, boolean reportReady) {
}
