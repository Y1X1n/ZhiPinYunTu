package com.zhipinyuntu.hub.service;

/**
 * 休眠策略（AI 失败重试退避；生产为 {@code Thread::sleep}，单测可注入无等待实现）。
 *
 * @author zhipinyuntu
 */
@FunctionalInterface
public interface Sleeper {

    /**
     * 休眠指定毫秒数。
     */
    void sleep(long millis) throws InterruptedException;
}
