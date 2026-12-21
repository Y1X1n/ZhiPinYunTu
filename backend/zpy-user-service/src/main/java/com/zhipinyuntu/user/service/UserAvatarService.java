package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.user.domain.User;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.error.UserErrorCode;
import com.zhipinyuntu.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 头像上传与公开文件读取（M8 个人中心 ACC-04）。
 *
 * <ul>
 *   <li>上传：jpg/jpeg/png/webp ≤ 2MB（扩展名 + 文件头魔数校验）；类型不符 60001，超限 60005，
 *       读取/存储失败 60004；存 S3 key {@code user/avatar/{uid}/{uuid}.{ext}}；</li>
 *   <li>更新 {@code avatar_url = /api/user/files/public/user/avatar/{uid}/{uuid}.{ext}}；
 *       成功后 best-effort 删除旧头像 S3 对象（失败仅记日志）；</li>
 *   <li>公开读取：仅允许 {@code user/avatar/} 前缀、前缀后非空、拒绝 {@code \} / {@code ..} / 控制字符、
 *       扩展名仅 jpg/jpeg/png/webp，其余或对象缺失统一 10002「文件不存在」。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class UserAvatarService {

    private static final Logger log = LoggerFactory.getLogger(UserAvatarService.class);

    /** 头像大小上限：2MB。 */
    public static final long MAX_FILE_SIZE_BYTES = 2L * 1024 * 1024;
    /** 头像 S3 key 前缀。 */
    public static final String KEY_PREFIX = "user/avatar/";
    /** 头像公开访问路径前缀（写入 avatar_url）。 */
    public static final String PUBLIC_URL_PREFIX = "/api/user/files/public/";

    private static final Map<String, String> ALLOWED_TYPES = Map.of(            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "webp", "image/webp");

    private final UserRepository userRepository;
    private final S3StorageClient s3StorageClient;

    public UserAvatarService(UserRepository userRepository, S3StorageClient s3StorageClient) {
        this.userRepository = userRepository;
        this.s3StorageClient = s3StorageClient;
    }

    /**
     * 上传当前用户头像并更新 avatar_url，返回最新用户信息。
     */
    public UserResponse uploadAvatar(long uid, MultipartFile file) {
        User user = userRepository.findById(uid)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
        if (!UserStatus.ACTIVE.name().equals(user.status())) {
            throw new BizException(CommonErrorCode.ACCOUNT_DISABLED);
        }
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new BizException(UserErrorCode.FILE_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String ext = extension(baseName(originalName));
        if (ext == null || !ALLOWED_TYPES.containsKey(ext)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException ex) {
            log.error("读取头像文件失败: uid={}, fileName={}", uid, baseName(originalName), ex);
            throw new BizException(UserErrorCode.FILE_UPLOAD_FAILED);
        }
        if (data.length > MAX_FILE_SIZE_BYTES) {
            throw new BizException(UserErrorCode.FILE_TOO_LARGE);
        }
        if (data.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "文件内容为空");
        }
        if (!magicMatches(ext, data)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        String key = KEY_PREFIX + uid + "/" + UUID.randomUUID() + "." + ext;
        try {
            s3StorageClient.put(key, data, ALLOWED_TYPES.get(ext));
        } catch (StorageException ex) {
            log.error("上传头像到对象存储失败: uid={}, key={}", uid, key, ex);
            throw new BizException(UserErrorCode.FILE_UPLOAD_FAILED);
        }
        String avatarUrl = PUBLIC_URL_PREFIX + key;
        String oldKey = keyFromAvatarUrl(user.avatarUrl());
        userRepository.updateAvatar(uid, avatarUrl);
        if (oldKey != null && !oldKey.equals(key)) {
            try {
                s3StorageClient.delete(oldKey);
            } catch (RuntimeException ex) {
                log.warn("删除旧头像对象失败: uid={}, key={}, error={}", uid, oldKey, ex.getClass().getSimpleName());
            }
        }
        return userRepository.findById(uid)
                .map(UserResponse::from)
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHENTICATED));
    }

    /**
     * 读取公开头像文件（M8 {@code GET /api/user/files/public/{*key}}）：
     * 仅允许 {@code user/avatar/} 前缀且前缀后必须有内容，拒绝 {@code \}、{@code ..}、控制字符，
     * 扩展名仅允许 jpg/jpeg/png/webp；否则或对象缺失统一 10002「文件不存在」。
     */
    public PublicFile loadPublicFile(String rawKey) {
        String key = rawKey == null ? "" : rawKey.trim();
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        if (!key.startsWith(KEY_PREFIX) || key.length() <= KEY_PREFIX.length()
                || key.contains("..") || key.contains("\\") || hasControlChar(key)) {
            throw fileNotFound();
        }
        String ext = extension(key);
        String contentType = ext == null ? null : ALLOWED_TYPES.get(ext);
        if (contentType == null) {
            throw fileNotFound();
        }
        byte[] data;
        try {
            data = s3StorageClient.get(key);
        } catch (StorageException ex) {
            throw fileNotFound();
        }
        if (data == null || data.length == 0) {
            throw fileNotFound();
        }
        return new PublicFile(data, contentType);
    }

    /**
     * 从公开头像 URL（{@code /api/user/files/public/user/avatar/...}）反推 S3 key；
     * 非本站头像 URL 或非法 key（前缀 / 路径字符 / 扩展名不合法）返回 null。
     */
    public static String keyFromAvatarUrl(String avatarUrl) {
        if (avatarUrl == null) {
            return null;
        }
        String url = avatarUrl.trim();
        if (!url.startsWith(PUBLIC_URL_PREFIX)) {
            return null;
        }
        String key = url.substring(PUBLIC_URL_PREFIX.length());
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        if (!key.startsWith(KEY_PREFIX) || key.length() <= KEY_PREFIX.length()
                || key.contains("..") || key.contains("\\") || hasControlChar(key)) {
            return null;
        }
        String ext = extension(key);
        if (ext == null || !ALLOWED_TYPES.containsKey(ext)) {
            return null;
        }
        return key;
    }

    private static BizException fileNotFound() {
        return new BizException(CommonErrorCode.PARAM_INVALID, "文件不存在");
    }

    private static boolean hasControlChar(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isISOControl(ch) || ch == 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * 公开文件字节与 Content-Type。
     */
    public record PublicFile(byte[] data, String contentType) {
    }

    private static String baseName(String originalFilename) {
        if (originalFilename == null) {
            return "";
        }
        int idx = Math.max(originalFilename.lastIndexOf('/'), originalFilename.lastIndexOf('\\'));
        return idx >= 0 ? originalFilename.substring(idx + 1).trim() : originalFilename;
    }

    private static String extension(String fileName) {
        if (fileName == null) {
            return null;
        }
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 校验文件头魔数：PNG / JPEG / WEBP，防止伪造扩展名上传任意文件。
     */
    private static boolean magicMatches(String ext, byte[] data) {
        return switch (ext) {
            case "png" -> data.length >= 8
                    && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
                    && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A;
            case "jpg", "jpeg" -> data.length >= 3
                    && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF;
            case "webp" -> data.length >= 12
                    && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
            default -> false;
        };
    }
}
