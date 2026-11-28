package ltd.ws01.zenithproxy.auth;

/**
 * 外部认证服务器调用失败。
 *
 * <p>{@link #getStatusCode()} 的取值约定：
 * <ul>
 *   <li>{@code > 0}：HTTP 状态码，服务端<b>明确拒绝</b>了请求（401 / 403 / 5xx…）</li>
 *   <li>{@code -1}：根本没拿到 HTTP 响应（连接失败、超时、URL 非法、响应无法解析）</li>
 * </ul>
 *
 * <p>区分这两类很重要：前者要提示"账号 / token 有问题"，后者要提示"认证服务器不可达"，
 * 否则用户只能看到一句笼统的 "login failed"，无法定位。
 */
public class YggdrasilException extends Exception {

    private final int statusCode;
    private final String errorCode;

    public YggdrasilException(final int statusCode, final String errorCode, final String message, final Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

    public int getStatusCode() {
        return statusCode;
    }

    /**
     * Yggdrasil 错误码（{@code error} 字段），如 {@code ForbiddenOperationException}；可能为 null。
     */
    public String getErrorCode() {
        return errorCode;
    }

    /**
     * 服务端明确拒绝（token 无效 / 过期 / 密码错误）。
     *
     * <p>只有这一类才值得 refresh token 后重试；超时、5xx 重试只会更糟。
     */
    public boolean isAuthRejected() {
        return statusCode == 401 || statusCode == 403;
    }

    /**
     * 没有拿到 HTTP 响应：网络不可达、超时、配置错误或响应解析失败。
     */
    public boolean isTransport() {
        return statusCode < 0;
    }
}
