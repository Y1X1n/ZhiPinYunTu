package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.service.UserService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部用户查询接口（{@code @InternalApi} + X-Internal-Token，直连服务端口不经网关；M5_CONTRACTS §1.1）。
 *
 * <p>供 company-service 邀请企业成员时按手机号查用户，不要求 JWT。</p>
 *
 * @author zhipinyuntu
 */
@InternalApi
@RestController
@RequestMapping("/api/user/internal")
public class InternalUserController {

    private final UserService userService;

    public InternalUserController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 按手机号查询用户（M5_CONTRACTS §1.1）：返回 {@code {id, nickname, phone, role, status}}；
     * 手机号非 11 位合法格式 → 10002；不存在 → 21001。
     */
    @GetMapping("/users/by-phone/{phone}")
    public Result<InternalUserResponse> getByPhone(@PathVariable("phone") String phone) {
        return Result.ok(userService.getByPhone(phone));
    }
}
