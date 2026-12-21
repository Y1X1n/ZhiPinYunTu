package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.company.dto.FileUploadResponse;
import com.zhipinyuntu.company.dto.LogoUploadResponse;
import com.zhipinyuntu.company.error.CompanyErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 企业文件上传与公开读取（HR-ENT-02 / HR-ENT-04，M1_CONTRACTS §2 + M8_CONTRACTS §2）。
 *
 * <ul>
 *   <li>资质文件（POST /api/company/files）：类型 jpg/jpeg/png/pdf（扩展名 + 文件头魔数）→ 不合法 60001；
 *       大小 ≤ 10MB → 超限 60005；写入 S3 key {@code company/cert/{uuid}.{ext}}；存储异常 → 60004。</li>
 *   <li>企业 Logo（POST /api/company/files/logo，M8）：类型 jpg/jpeg/png/webp、≤ 2MB；
 *       写入 S3 key {@code company/logo/{uuid}.{ext}}，返回相对公开路径。</li>
 *   <li>公开读取（GET /api/company/files/public/{*key}，M8）：仅允许 {@code company/logo/} 前缀，
 *       否则 10002「文件不存在」；对象缺失同样 10002「文件不存在」。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class CompanyFileService {

    private static final Logger log = LoggerFactory.getLogger(CompanyFileService.class);

    /** 资质文件大小上限：10MB。 */
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024;
    /** 资质文件 S3 key 前缀。 */
    public static final String KEY_PREFIX = "company/cert/";
    /** 企业 Logo 大小上限：2MB（M8_CONTRACTS §2）。 */
    public static final long MAX_LOGO_SIZE_BYTES = 2L * 1024 * 1024;
    /** 企业 Logo S3 key 前缀（同时是公开读取接口允许的唯一前缀）。 */
    public static final String LOGO_KEY_PREFIX = "company/logo/";
    /** 企业 Logo 公开访问 URL 前缀。 */
    public static final String LOGO_PUBLIC_URL_PREFIX = "/api/company/files/public/";

    private static final Map<String, String> ALLOWED_TYPES = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "pdf", "application/pdf");

    private static final Map<String, String> LOGO_TYPES = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "webp", "image/webp");

    /**
     * 公开文件读取结果：字节内容 + 按扩展名推导的 Content-Type。
     */
    public record PublicFile(byte[] data, String contentType) {
    }

    private final S3StorageClient s3StorageClient;

    public CompanyFileService(S3StorageClient s3StorageClient) {
        this.s3StorageClient = s3StorageClient;
    }

    /**
     * 上传资质文件并返回 {@code {fileKey, fileName}}。
     */
    public FileUploadResponse uploadQualFile(MultipartFile file) {
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new BizException(CompanyErrorCode.FILE_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String fileName = baseName(originalName);
        String ext = extension(fileName);
        if (ext == null || !ALLOWED_TYPES.containsKey(ext)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        byte[] data = readBytes(file);
        if (data.length > MAX_FILE_SIZE_BYTES) {
            throw new BizException(CompanyErrorCode.FILE_TOO_LARGE);
        }
        if (data.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "文件内容为空");
        }
        if (!magicMatches(ext, data)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        String fileKey = KEY_PREFIX + UUID.randomUUID() + "." + ext;
        try {
            s3StorageClient.put(fileKey, data, ALLOWED_TYPES.get(ext));
        } catch (StorageException ex) {
            log.error("上传资质文件到对象存储失败: fileKey={}", fileKey, ex);
            throw new BizException(CompanyErrorCode.FILE_UPLOAD_FAILED);
        }
        return new FileUploadResponse(fileKey, fileName);
    }

    /**
     * 上传企业 Logo（M8_CONTRACTS §2 POST /api/company/files/logo）：
     * 类型 jpg/jpeg/png/webp（扩展名 + 文件头魔数）→ 不合法 60001；大小 ≤ 2MB → 超限 60005；
     * 写入 S3 key {@code company/logo/{uuid}.{ext}}（存储异常 60004）；
     * 返回相对公开访问路径 {@code /api/company/files/public/company/logo/{uuid}.{ext}}。
     */
    public LogoUploadResponse uploadLogo(MultipartFile file) {
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > MAX_LOGO_SIZE_BYTES) {
            throw new BizException(CompanyErrorCode.FILE_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String ext = extension(baseName(originalName));
        if (ext == null || !LOGO_TYPES.containsKey(ext)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        byte[] data = readBytes(file);
        if (data.length > MAX_LOGO_SIZE_BYTES) {
            throw new BizException(CompanyErrorCode.FILE_TOO_LARGE);
        }
        if (data.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "文件内容为空");
        }
        if (!logoMagicMatches(ext, data)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        String fileKey = LOGO_KEY_PREFIX + UUID.randomUUID() + "." + ext;
        try {
            s3StorageClient.put(fileKey, data, LOGO_TYPES.get(ext));
        } catch (StorageException ex) {
            log.error("上传企业 Logo 到对象存储失败: fileKey={}", fileKey, ex);
            throw new BizException(CompanyErrorCode.FILE_UPLOAD_FAILED);
        }
        return new LogoUploadResponse(LOGO_PUBLIC_URL_PREFIX + fileKey);
    }

    /**
     * 公开读取企业 Logo（M8_CONTRACTS §2 GET /api/company/files/public/{*key}）：
     * 仅允许 {@code company/logo/} 前缀与图片扩展名（否则 10002「文件不存在」）；
     * 对象缺失 / 存储异常 → 同上 10002「文件不存在」。
     */
    public PublicFile getPublicFile(String rawKey) {
        String key = rawKey == null ? "" : rawKey.trim();
        // {*key} 路径变量包含前导斜杠（如 /company/logo/xxx.png）
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        if (!key.startsWith(LOGO_KEY_PREFIX) || key.length() <= LOGO_KEY_PREFIX.length()
                || key.contains("..") || key.contains("\\")) {
            throw fileNotFound();
        }
        String ext = extension(key);
        String contentType = ext == null ? null : LOGO_TYPES.get(ext);
        if (contentType == null) {
            throw fileNotFound();
        }
        byte[] data;
        try {
            data = s3StorageClient.get(key);
        } catch (StorageException ex) {
            log.warn("读取企业公开文件失败 key={}: {}", key, ex.getClass().getSimpleName());
            throw fileNotFound();
        }
        if (data == null || data.length == 0) {
            throw fileNotFound();
        }
        return new PublicFile(data, contentType);
    }

    private static BizException fileNotFound() {
        return new BizException(CommonErrorCode.PARAM_INVALID, "文件不存在");
    }

    private static byte[] readBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException ex) {
            log.error("读取上传文件失败: fileName={}", file.getOriginalFilename(), ex);
            throw new BizException(CompanyErrorCode.FILE_UPLOAD_FAILED);
        }
    }

    private static String baseName(String originalFilename) {
        if (originalFilename == null) {
            return "";
        }
        int idx = Math.max(originalFilename.lastIndexOf('/'), originalFilename.lastIndexOf('\\'));
        return idx >= 0 ? originalFilename.substring(idx + 1).trim() : originalFilename;
    }

    private static String extension(String fileName) {
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 校验文件头魔数：PNG / JPEG / PDF，防止伪造扩展名上传任意文件。
     */
    private static boolean magicMatches(String ext, byte[] data) {
        return switch (ext) {
            case "png" -> data.length >= 8
                    && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
                    && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A;
            case "jpg", "jpeg" -> data.length >= 3
                    && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF;
            case "pdf" -> data.length >= 5
                    && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F' && data[4] == '-';
            default -> false;
        };
    }

    /**
     * 校验图片文件头魔数：PNG / JPEG / WebP（RIFF....WEBP）。
     */
    private static boolean logoMagicMatches(String ext, byte[] data) {
        return switch (ext) {
            case "png" -> magicMatches("png", data);
            case "jpg", "jpeg" -> magicMatches("jpg", data);
            case "webp" -> data.length >= 12
                    && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
            default -> false;
        };
    }
}
