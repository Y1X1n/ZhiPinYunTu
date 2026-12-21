package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.ChannelEvent;
import com.zhipinyuntu.job.dto.ChannelListItem;
import com.zhipinyuntu.job.dto.ChannelTestResult;
import com.zhipinyuntu.job.dto.ChannelUpsertRequest;
import com.zhipinyuntu.job.dto.ChannelView;
import com.zhipinyuntu.job.service.ChannelService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端渠道分发接口（CHN-01 / M8_CONTRACTS §5.2 {@code /api/job/admin/channels}）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code system:manage}（不符合 20003）；列表 / 新建 / 编辑响应均不返回 secret。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/admin/channels")
public class ChannelAdminController {

    private final ChannelService channelService;

    public ChannelAdminController(ChannelService channelService) {
        this.channelService = channelService;
    }

    /**
     * 渠道列表（含统计 deliveries / success / failed / callbacks，不返回 secret）。
     */
    @GetMapping
    public Result<List<ChannelListItem>> list() {
        Roles.requireAdmin("system:manage");
        return Result.ok(channelService.listChannels());
    }

    /**
     * 新建渠道：{@code {name*, webhookUrl*, secret*, enabled?}}。
     */
    @PostMapping
    public Result<ChannelView> create(@RequestBody(required = false) ChannelUpsertRequest request) {
        Roles.requireAdmin("system:manage");
        return Result.ok(channelService.createChannel(request));
    }

    /**
     * 编辑渠道：{@code {name?, webhookUrl?, secret?, enabled?}}（secret 缺省 / 空 = 不变）；不存在 40016。
     */
    @PutMapping("/{id}")
    public Result<ChannelView> update(@PathVariable("id") long id,
                                      @RequestBody(required = false) ChannelUpsertRequest request) {
        Roles.requireAdmin("system:manage");
        return Result.ok(channelService.updateChannel(id, request));
    }

    /**
     * 删除渠道（级联删除分发 / 回传记录）；不存在 40016；{@code data: null}。
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable("id") long id) {
        Roles.requireAdmin("system:manage");
        channelService.deleteChannel(id);
        return Result.ok();
    }

    /**
     * 测试推送（同步 PING）：记录 job_id=0 / event=PING 的分发，返回 {@code {status, httpStatus, error}}。
     */
    @PostMapping("/{id}/test")
    public Result<ChannelTestResult> test(@PathVariable("id") long id) {
        Roles.requireAdmin("system:manage");
        return Result.ok(channelService.testPush(id));
    }

    /**
     * 渠道事件分页（delivery + callback 合并倒序）：{@code ?page=&pageSize=}。
     */
    @GetMapping("/{id}/events")
    public Result<PageResult<ChannelEvent>> events(
            @PathVariable("id") long id,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("system:manage");
        return Result.ok(channelService.listEvents(id, page, pageSize));
    }
}
