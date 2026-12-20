package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.Size;

/**
 * 个人中心资料修改请求（ACC-04）：字段均可选，未传（null）表示不修改。
 *
 * @author zhipinyuntu
 */
public record UpdateProfileRequest(

        @Size(max = 64, message = "昵称不超过 64 个字符")
        String nickname,

        @Size(max = 500, message = "头像地址不超过 500 个字符")
        String avatarUrl
) {
}
