package com.zhipinyuntu.company.dto;

import jakarta.validation.constraints.Size;

/**
 * 冻结企业请求体（M6_CONTRACTS §3）：{@code {reason?}}（选填，未填 / 空白时通知内容按「平台风控」）。
 */
public record FreezeRequest(
        @Size(max = 500, message = "冻结原因不能超过 500 字")
        String reason) {
}
