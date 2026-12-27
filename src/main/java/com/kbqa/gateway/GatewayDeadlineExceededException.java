package com.kbqa.gateway;

/**
 * 请求总预算（deadline）用尽。
 *
 * <p>它与 {@link GatewayTimeoutException} 的区别决定了重试策略：单次尝试超时是"可重试"的，
 * 而总预算用尽再重试只会更慢，所以这里被分类为<b>不可重试</b>，直接停止后续候选。
 */
public class GatewayDeadlineExceededException extends RuntimeException {

    public GatewayDeadlineExceededException(String message) {
        super(message);
    }
}
