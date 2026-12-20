package com.zhipinyuntu.resume.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.common.storage.StorageException;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.dto.AttachmentParseResponse;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 简历附件上传与解析（M1_CONTRACTS §5 POST /api/resume/attachments）。
 *
 * <p>流程：校验（pdf / doc / docx，≤10MB；类型不符 60001，超限 60005，空文件 10002，缺失 10001）
 * → 存 S3 key {@code resume/attachments/{uuid}.{ext}}（失败 60004）
 * → multipart 转发 AI {@code POST /api/ai/resume/parse}（字段名 {@code file}；失败 / 422 → 41004）
 * → 返回 {@code {fileKey, fileName, parsed}}（不落库，前端确认后走 PUT）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class ResumeAttachmentService {

    private static final Logger log = LoggerFactory.getLogger(ResumeAttachmentService.class);

    /** 附件简历大小上限：10MB。 */
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024;
    /** 附件简历 S3 key 前缀。 */
    public static final String KEY_PREFIX = "resume/attachments/";

    private static final Map<String, String> ALLOWED_TYPES = Map.of(
            "pdf", "application/pdf",
            "doc", "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final S3StorageClient s3StorageClient;
    private final AiClient aiClient;

    public ResumeAttachmentService(S3StorageClient s3StorageClient, AiClient aiClient) {
        this.s3StorageClient = s3StorageClient;
        this.aiClient = aiClient;
    }

    /**
     * 上传附件简历并转发 AI 解析。
     */
    public AttachmentParseResponse uploadAndParse(MultipartFile file) {
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new BizException(ResumeErrorCode.FILE_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String fileName = baseName(originalName);
        String ext = extension(fileName);
        if (ext == null || !ALLOWED_TYPES.containsKey(ext)) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException ex) {
            log.error("读取上传简历附件失败: fileName={}", fileName, ex);
            throw new BizException(ResumeErrorCode.FILE_UPLOAD_FAILED);
        }
        if (data.length > MAX_FILE_SIZE_BYTES) {
            throw new BizException(ResumeErrorCode.FILE_TOO_LARGE);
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
            log.error("上传简历附件到对象存储失败: fileKey={}", fileKey, ex);
            throw new BizException(ResumeErrorCode.FILE_UPLOAD_FAILED);
        }
        // 转发给 AI 的文件名使用 ASCII（仅扩展名对 AI 抽文本有意义，避免非 ASCII 文件名的 multipart 编码差异）
        Map<String, Object> parsed;
        try {
            parsed = aiClient.parseResume(data, "resume." + ext, TraceContext.current());
        } catch (BizException ex) {
            if (ex.getCode() == ResumeErrorCode.RESUME_PARSE_FAILED.code()) {
                throw ex;
            }
            throw new BizException(ResumeErrorCode.RESUME_PARSE_FAILED);
        } catch (RuntimeException ex) {
            throw new BizException(ResumeErrorCode.RESUME_PARSE_FAILED);
        }
        return new AttachmentParseResponse(fileKey, fileName, parsed);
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
     * 校验文件头魔数：PDF / DOCX（ZIP）/ 旧版 DOC（OLE2），防止伪造扩展名上传任意文件。
     */
    private static boolean magicMatches(String ext, byte[] data) {
        return switch (ext) {
            case "pdf" -> data.length >= 5
                    && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F' && data[4] == '-';
            case "docx" -> data.length >= 4
                    && data[0] == 'P' && data[1] == 'K' && data[2] == 0x03 && data[3] == 0x04;
            case "doc" -> data.length >= 8
                    && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF
                    && (data[2] & 0xFF) == 0x11 && (data[3] & 0xFF) == 0xE0
                    && (data[4] & 0xFF) == 0xA1 && (data[5] & 0xFF) == 0xB1
                    && (data[6] & 0xFF) == 0x1A && (data[7] & 0xFF) == 0xE1;
            default -> false;
        };
    }
}
