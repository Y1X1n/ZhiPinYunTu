package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.Size;

/**
 * 个人中心资料修改请求（ACC-04）：字段均可选，未传（null）表示不修改。
 *
 * <p>M8：新增可选 {@code email}（≤100；去空白小写；空串表示清空；格式/唯一性由 service 校验）。</p>
 *
 * @author zhipinyuntu
 */
public record UpdateProfileRequest(

        @Size(max = 64, message = "昵称不超过 64 个字符")
        String nickname,

        @Size(max = 500, message = "头像地址不超过 500 个字符")
        String avatarUrl,

        @Size(max = 100, message = "邮箱不超过 100 个字符")
        String email
) {
}
