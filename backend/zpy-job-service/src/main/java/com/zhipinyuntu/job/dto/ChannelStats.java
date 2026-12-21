package com.zhipinyuntu.job.dto;

/**
 * 分发渠道统计（M8_CONTRACTS §5.2）：分发总数 / 成功 / 失败 / 回传数。
 *
 * @param deliveries 分发记录总数
 * @param success    分发成功数
 * @param failed     分发失败数
 * @param callbacks  回传记录数
 * @author zhipinyuntu
 */
public record ChannelStats(long deliveries, long success, long failed, long callbacks) {

    public static ChannelStats empty() {
        return new ChannelStats(0, 0, 0, 0);
    }
}
