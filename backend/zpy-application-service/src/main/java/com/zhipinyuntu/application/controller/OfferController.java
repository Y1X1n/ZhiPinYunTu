package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.OfferCreateRequest;
import com.zhipinyuntu.application.dto.OfferHrListItem;
import com.zhipinyuntu.application.dto.OfferSeekerView;
import com.zhipinyuntu.application.service.OfferService;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Offer 接口（M2_CONTRACTS §1.4 {@code /api/application}）。
 *
 * <ul>
 *   <li>POST {@code /applications/{id}/offer}：HR（本企业）发放 / 重新发放 Offer（D9 规则）；</li>
 *   <li>GET {@code /offers/mine}：SEEKER 本人 Offer 列表（懒过期）；</li>
 *   <li>GET {@code /offers/{id}}：详情（SEEKER 本人 / HR 本企业，HR 视角额外 seekerName）；</li>
 *   <li>GET {@code /offers}：HR 本企业 Offer 列表（懒过期）；</li>
 *   <li>POST {@code /offers/{id}/accept}：SEEKER 本人接受 Offer（入职结案）；</li>
 *   <li>POST {@code /offers/{id}/decline}：SEEKER 本人拒绝 Offer。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class OfferController {

    private final OfferService offerService;

    public OfferController(OfferService offerService) {
        this.offerService = offerService;
    }

    /**
     * 发放 / 重新发放 Offer（HR 本企业）：body {@code {position*, salaryDetail*, onboardDate?, workLocation?,
     * validUntil*, remark?}}。
     */
    @PostMapping("/applications/{id}/offer")
    public Result<OfferSeekerView> create(
            @PathVariable("id") long id,
            @RequestBody(required = false) OfferCreateRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(offerService.create(hrUid, authorization, id, request));
    }

    /**
     * 本人 Offer 列表（SEEKER，懒过期）。
     */
    @GetMapping("/offers/mine")
    public Result<PageResult<OfferSeekerView>> listMine(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(offerService.listMine(seekerUid, page, pageSize));
    }

    /**
     * Offer 详情（SEEKER 本人 / HR 本企业）：不存在 40045；越权 20003。
     */
    @GetMapping("/offers/{id}")
    public Result<Object> detail(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        AuthUser user = UserContext.require();
        return Result.ok(offerService.detail(user.uid(), user.role(), authorization, id));
    }

    /**
     * 本企业 Offer 列表（HR，懒过期）。
     */
    @GetMapping("/offers")
    public Result<PageResult<OfferHrListItem>> listForHr(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(offerService.listForHr(hrUid, authorization, page, pageSize));
    }

    /**
     * 接受 Offer（SEEKER 本人）：仅 SENT；过期 40048；成功置 ACCEPTED + 投递 ACCEPTED + 通知 HR。
     */
    @PostMapping("/offers/{id}/accept")
    public Result<OfferSeekerView> accept(@PathVariable("id") long id) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(offerService.accept(seekerUid, id));
    }

    /**
     * 拒绝 Offer（SEEKER 本人）：仅 SENT；过期 40048；成功置 DECLINED + 投递 DECLINED + 通知 HR。
     */
    @PostMapping("/offers/{id}/decline")
    public Result<OfferSeekerView> decline(@PathVariable("id") long id) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(offerService.decline(seekerUid, id));
    }
}
