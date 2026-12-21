package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.CallbackResponse;
import com.zhipinyuntu.job.service.ChannelDispatchService;
import com.zhipinyuntu.job.service.ChannelService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道回传接口（CHN-02 / M8_CONTRACTS §5.2 {@code POST /api/job/channels/{channelId}/callback}）。
 *
 * <p>{@link PublicApi} 免登录 + 原始 body HMAC-SHA256 签名校验（{@code X-Zpy-Signature: sha256=<hex>}）：
 * 渠道不存在 40016；签名缺失 / 不符 20003；请求体校验失败 10002；成功写 dist_callbacks 并返回 {@code {received: true}}。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/channels")
public class ChannelCallbackController {

    private final ChannelService channelService;

    public ChannelCallbackController(ChannelService channelService) {
        this.channelService = channelService;
    }

    /**
     * 渠道回传（VIEW / APPLICATION / CLICK）：原始 body 验签后落库。
     */
    @PublicApi
    @PostMapping("/{channelId}/callback")
    public Result<CallbackResponse> callback(
            @PathVariable("channelId") long channelId,
            @RequestHeader(value = ChannelDispatchService.HEADER_SIGNATURE, required = false) String signature,
            @RequestBody(required = false) byte[] rawBody) {
        return Result.ok(channelService.handleCallback(channelId, signature, rawBody));
    }
}
