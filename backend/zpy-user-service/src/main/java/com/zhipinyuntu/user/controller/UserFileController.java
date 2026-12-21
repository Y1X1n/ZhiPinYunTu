package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.user.service.UserAvatarService;
import com.zhipinyuntu.user.service.UserAvatarService.PublicFile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户公开文件接口（M8）：头像读取，免登录（{@link PublicApi}）。
 *
 * <p>仅允许 {@code user/avatar/} 前缀，其它或缺失统一 10002「文件不存在」；
 * 返回字节 + 按扩展名 Content-Type + {@code Cache-Control: public, max-age=86400}。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user")
public class UserFileController {

    private final UserAvatarService userAvatarService;

    public UserFileController(UserAvatarService userAvatarService) {
        this.userAvatarService = userAvatarService;
    }

    /**
     * 公开读取头像文件：{@code GET /api/user/files/public/{*key}}。
     */
    @PublicApi
    @GetMapping("/files/public/{*key}")
    public ResponseEntity<byte[]> publicFile(@PathVariable("key") String key) {
        PublicFile file = userAvatarService.loadPublicFile(key);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                .body(file.data());
    }
}
