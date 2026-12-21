package com.zhipinyuntu.application.service;

import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.RecordingListResponse;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.storage.S3StorageClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 面试录音回放业务（M8_CONTRACTS §7 / HR-INT-03 录音回放，D12）。
 *
 * <ul>
 *   <li>权限：HR 且属于邀约所属企业（复用 {@link InterviewInviteService#requireHrCompanyInvite}）：
 *       邀约不存在 40040；非本企业 / 无企业 20003；</li>
 *   <li>列表：读 Mongo 会话 items，仅返回 {@code audioKeys} 非空的题目；fileName 取 key 最后一段，
 *       contentType 按扩展名 wav/webm/mp3/ogg/m4a 映射，缺省 {@code application/octet-stream}；</li>
 *   <li>下载：校验 key 以 {@code interview/audio/{inviteId}/} 开头（否则 10002「录音标识不合法」）→
 *       {@link S3StorageClient#get} 取字节；缺失 / 异常 → 40051。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class InterviewRecordingService {

    private static final Logger log = LoggerFactory.getLogger(InterviewRecordingService.class);

    /** 面试录音 S3 key 前缀（与 {@link InterviewRoomService#AUDIO_KEY_PREFIX} 一致）：interview/audio/{inviteId}/。 */
    public static final String AUDIO_KEY_PREFIX = InterviewRoomService.AUDIO_KEY_PREFIX;

    /** 录音扩展名 → Content-Type（M8_CONTRACTS §7）。 */
    private static final Map<String, String> CONTENT_TYPES = Map.of(
            "wav", "audio/wav",
            "webm", "audio/webm",
            "mp3", "audio/mpeg",
            "ogg", "audio/ogg",
            "m4a", "audio/mp4");

    /** 未知扩展名缺省 Content-Type。 */
    public static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private final InterviewInviteService inviteService;
    private final InterviewSessionRepository sessionRepository;
    private final S3StorageClient s3StorageClient;

    public InterviewRecordingService(InterviewInviteService inviteService,
                                     InterviewSessionRepository sessionRepository,
                                     S3StorageClient s3StorageClient) {
        this.inviteService = inviteService;
        this.sessionRepository = sessionRepository;
        this.s3StorageClient = s3StorageClient;
    }

    /**
     * 录音列表（HR 本企业）：邀约不存在 40040；越权 20003；无会话 / 无录音返回 {@code {inviteId, items: []}}。
     */
    public RecordingListResponse listRecordings(long inviteId, String authorization) {
        inviteService.requireHrCompanyInvite(inviteId, authorization);
        InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
        if (session == null || session.getItems() == null || session.getItems().isEmpty()) {
            return new RecordingListResponse(inviteId, List.of());
        }
        List<RecordingListResponse.Item> items = new ArrayList<>();
        for (InterviewSessionItem item : session.getItems()) {
            List<String> keys = item.getAudioKeys();
            if (keys == null || keys.isEmpty()) {
                continue;
            }
            List<RecordingListResponse.Recording> recordings = new ArrayList<>();
            for (String key : keys) {
                if (key == null || key.isBlank()) {
                    continue;
                }
                recordings.add(new RecordingListResponse.Recording(key, fileNameOf(key), contentTypeOf(key)));
            }
            if (recordings.isEmpty()) {
                continue;
            }
            items.add(new RecordingListResponse.Item(
                    item.getIndex(), item.getIndex(), item.getQuestion(), recordings));
        }
        return new RecordingListResponse(inviteId, items);
    }

    /**
     * 录音二进制（HR 本企业）：邀约不存在 40040；越权 20003；key 非法（空 / 非本邀约前缀）10002；
     * S3 缺失 / 读取异常 40051。
     */
    public RecordingFile downloadRecording(long inviteId, String key, String authorization) {
        inviteService.requireHrCompanyInvite(inviteId, authorization);
        if (!isValidAudioKey(inviteId, key)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "录音标识不合法");
        }
        byte[] data;
        try {
            data = s3StorageClient.get(key);
        } catch (RuntimeException ex) {
            log.warn("读取面试录音失败 inviteId={} key={}: {}", inviteId, key, ex.toString());
            throw new BizException(ApplicationErrorCode.RECORDING_NOT_FOUND);
        }
        if (data == null || data.length == 0) {
            log.warn("面试录音内容为空 inviteId={} key={}", inviteId, key);
            throw new BizException(ApplicationErrorCode.RECORDING_NOT_FOUND);
        }
        return new RecordingFile(key, fileNameOf(key), contentTypeOf(key), data);
    }

    /**
     * key 必须非空且以 {@code interview/audio/{inviteId}/} 开头，其后至少一段文件名，且不含路径穿越片段 / 反斜杠 /
     * 控制字符（防越权读取其它邀约录音）。
     */
    static boolean isValidAudioKey(long inviteId, String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String prefix = AUDIO_KEY_PREFIX + inviteId + "/";
        if (!key.startsWith(prefix) || key.length() == prefix.length()) {
            return false;
        }
        if (key.contains("..") || key.indexOf('\\') >= 0) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return false;
            }
        }
        return true;
    }

    /**
     * key 最后一段作为文件名。
     */
    static String fileNameOf(String key) {
        int idx = key.lastIndexOf('/');
        return idx >= 0 ? key.substring(idx + 1) : key;
    }

    /**
     * 按 key 扩展名映射 Content-Type（wav/webm/mp3/ogg/m4a，缺省 application/octet-stream）。
     */
    static String contentTypeOf(String key) {
        String fileName = fileNameOf(key);
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return DEFAULT_CONTENT_TYPE;
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return CONTENT_TYPES.getOrDefault(ext, DEFAULT_CONTENT_TYPE);
    }

    /**
     * 录音下载结果：控制器据此组装 {@code ResponseEntity<byte[]>}（Content-Type / Content-Disposition）。
     *
     * @param key         S3 对象 key
     * @param fileName    key 最后一段
     * @param contentType 按扩展名映射的 MIME 类型
     * @param data        录音字节
     */
    public record RecordingFile(String key, String fileName, String contentType, byte[] data) {
    }
}
