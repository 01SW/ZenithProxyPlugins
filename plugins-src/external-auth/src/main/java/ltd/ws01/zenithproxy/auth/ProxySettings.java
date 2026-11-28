package ltd.ws01.zenithproxy.auth;

import java.util.Objects;

/**
 * 认证 HTTP 使用的代理设置。
 *
 * <p>刻意不直接引用 ZenithProxy 的 {@code Config.ConnectionProxy}：
 * 这样传输层可以脱离代理进程做单元测试，映射逻辑放在 {@code AuthSessionManager} 里。
 */
public record ProxySettings(
    Type type,
    String host,
    int port,
    String username,
    String password
) {
    public enum Type {
        HTTP, SOCKS4, SOCKS5
    }

    public ProxySettings {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(host, "host");
        if (host.isBlank()) throw new IllegalArgumentException("proxy host is empty");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("proxy port out of range: " + port);
    }

    public boolean hasAuthentication() {
        return username != null && !username.isEmpty();
    }

    /** 日志 / 状态展示用；<b>不含密码</b>。 */
    public String describe() {
        return type + " " + host + ":" + port + (hasAuthentication() ? " (auth)" : "");
    }

    /** 客户端缓存 key（含密码，仅内存使用，不打印）。 */
    public String cacheKey() {
        return type + "|" + host + "|" + port + "|" + (username == null ? "" : username)
            + "|" + (password == null ? "" : password);
    }

    @Override
    public String toString() {
        return describe();
    }
}
