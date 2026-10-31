package ltd.ws01.zenithproxy.auth;

import com.zenith.util.config.Config;
import ltd.ws01.zenithproxy.ExternalAuthConfig;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static com.zenith.Globals.CONFIG;
import static com.zenith.Globals.EXECUTOR;
import static com.zenith.Globals.saveConfigAsync;

/**
 * 进程内唯一的外部认证会话。
 *
 * <p>职责：
 * <ul>
 *   <li><b>懒认证</b>：第一次需要 token 时才发 authenticate，之后复用缓存</li>
 *   <li><b>join 重试</b>：只有 401/403 才 refresh / 重新认证并重试一次；
 *       超时和 5xx 直接失败（重试只会把"服务器挂了"变成"登录超时"）</li>
 *   <li><b>身份对齐</b>：认证成功后把 {@code CONFIG.authentication} 的
 *       username / offlineUUID 改成认证服务器的档案，保证重连时 hello 包带的是正确身份</li>
 * </ul>
 *
 * <p><b>为什么 token 只在内存里</b>：Drasl 默认 token 到 2038 年才过期（{@code TokenExpireSec=0}），
 * 进程重启时重新认证一次的成本（一次 HTTP）远低于把 token 落盘带来的泄漏风险。
 */
public final class AuthSessionManager {

    /** 密码环境变量：配置里留空时从这里取，避免明文写进 plugins/config。 */
    public static final String PASSWORD_ENV = "ZP_EXT_AUTH_PASSWORD";

    private final Object authLock = new Object();

    private volatile AuthSession session;
    private volatile long authenticatedAtMillis;
    private volatile long lastAuthAttemptMillis;

    private volatile String lastError;
    private volatile long lastErrorAtMillis;

    private final AtomicLong authCount = new AtomicLong();
    private final AtomicLong joinAttempts = new AtomicLong();
    private final AtomicLong joinFailures = new AtomicLong();

    private volatile YggdrasilClient client;
    private volatile String clientKey;

    // ------------------------------------------------------------------
    // 配置
    // ------------------------------------------------------------------

    public ExternalAuthConfig config() {
        return ExternalAuthPlugin.CONFIG;
    }

    public boolean isEnabled() {
        final ExternalAuthConfig config = config();
        return config != null && config.enabled;
    }

    /**
     * 配置不可用时的原因；可用时返回 null。
     *
     * <p>只要这里返回非 null，插件就<b>完全不介入</b>登录流程——
     * 让上游按原样报 {@code AUTH_REQUIRED}，比抛一个自己都看不懂的错误好。
     */
    public String configurationProblem() {
        final ExternalAuthConfig config = config();
        if (config == null) return "plugin config is not loaded";
        if (config.apiBaseUrl == null || config.apiBaseUrl.isBlank()) {
            return "apiBaseUrl is empty";
        }
        try {
            YggdrasilClient.normalizeBaseUrl(config.apiBaseUrl);
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
        if (config.username == null || config.username.isBlank()) {
            return "username is empty";
        }
        if (password() == null || password().isEmpty()) {
            return "password is empty (set config `password` or env " + PASSWORD_ENV + ")";
        }
        if (config.httpTimeoutSeconds < 1) {
            return "httpTimeoutSeconds must be >= 1";
        }
        return null;
    }

    /**
     * 插件是否应该接管 hello 包。关闭或未配置时一律返回 false，交回上游。
     */
    public boolean isActive() {
        return isEnabled() && configurationProblem() == null;
    }

    /**
     * 密码：配置优先，其次环境变量。刻意不 trim 密码——前后空格可能是有意义的字符。
     */
    public String password() {
        final ExternalAuthConfig config = config();
        if (config == null) return null;
        if (config.password != null && !config.password.isEmpty()) {
            return config.password;
        }
        final String fromEnv = System.getenv(PASSWORD_ENV);
        return fromEnv == null || fromEnv.isEmpty() ? null : fromEnv;
    }

    /** 规范化后的 API 根地址，配置非法时返回 null（只用于展示）。 */
    public String normalizedApiBaseUrl() {
        final ExternalAuthConfig config = config();
        if (config == null || config.apiBaseUrl == null || config.apiBaseUrl.isBlank()) return null;
        try {
            return YggdrasilClient.normalizeBaseUrl(config.apiBaseUrl);
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 认证
    // ------------------------------------------------------------------

    public AuthSession cachedSession() {
        return session;
    }

    /**
     * 有缓存就返回，没有就认证。并发调用只会发起一次认证。
     */
    public AuthSession getOrAuthenticate() throws YggdrasilException {
        final AuthSession cached = session;
        if (cached != null) return cached;
        synchronized (authLock) {
            if (session != null) return session;
            return doAuthenticate();
        }
    }

    /**
     * 强制重新认证（忽略缓存）。{@code extauth test} 用它验证配置。
     */
    public AuthSession authenticateFresh() throws YggdrasilException {
        synchronized (authLock) {
            return doAuthenticate();
        }
    }

    /**
     * refresh 当前 token；没有缓存或 refresh 被拒时退回完整认证。
     */
    public AuthSession refreshNow() throws YggdrasilException {
        final AuthSession current = session;
        if (current == null) return authenticateFresh();
        return renew(current);
    }

    private AuthSession doAuthenticate() throws YggdrasilException {
        lastAuthAttemptMillis = System.currentTimeMillis();
        authCount.incrementAndGet();
        final String problem = configurationProblem();
        if (problem != null) {
            throw new YggdrasilException(-1, "InvalidConfig",
                "external auth is not configured: " + problem, null);
        }
        final ExternalAuthConfig config = config();
        final String username = config.username;
        final String password = password();
        try {
            final AuthSession authenticated = client().authenticate(username, password, config.clientToken);
            store(authenticated);
            applyIdentity(authenticated);
            LOG().info("external auth: authenticated as {} via {}", authenticated.describe(), client().getBaseUrl());
            return authenticated;
        } catch (final YggdrasilException e) {
            recordError(e);
            throw e;
        }
    }

    private AuthSession renew(final AuthSession current) throws YggdrasilException {
        if (current.clientToken() != null && !current.clientToken().isBlank()) {
            try {
                final AuthSession refreshed = client().refresh(current);
                store(refreshed);
                applyIdentity(refreshed);
                LOG().info("external auth: refreshed token for {}", refreshed.describe());
                return refreshed;
            } catch (final YggdrasilException e) {
                LOG().warn("external auth: token refresh failed ({}), falling back to full authentication", e.getMessage());
            }
        }
        try {
            return authenticateFresh();
        } catch (final YggdrasilException e) {
            // 只有服务端明确拒绝时才丢弃旧 token；网络错误时它可能仍然有效
            if (e.isAuthRejected()) invalidate();
            throw e;
        }
    }

    private void store(final AuthSession authenticated) {
        synchronized (authLock) {
            this.session = authenticated;
            this.authenticatedAtMillis = System.currentTimeMillis();
        }
    }

    /** 丢弃缓存，下次需要 token 时重新认证。 */
    public void invalidate() {
        synchronized (authLock) {
            this.session = null;
            this.authenticatedAtMillis = 0L;
        }
    }

    private YggdrasilClient client() throws YggdrasilException {
        final ExternalAuthConfig config = config();
        final String key = config.apiBaseUrl + "|" + config.httpTimeoutSeconds;
        YggdrasilClient current = client;
        if (current != null && key.equals(clientKey)) return current;
        synchronized (authLock) {
            if (client != null && key.equals(clientKey)) return client;
            try {
                client = new YggdrasilClient(config.apiBaseUrl, config.httpTimeoutSeconds);
                clientKey = key;
                return client;
            } catch (final IllegalArgumentException e) {
                throw new YggdrasilException(-1, "InvalidConfig", e.getMessage(), e);
            }
        }
    }

    // ------------------------------------------------------------------
    // join
    // ------------------------------------------------------------------

    /**
     * 向外部 sessionserver 声明「即将以该 profile 加入 serverId 对应的服务器」。
     *
     * <p>{@code serverId} 是每次连接新算出来的 hash，所以<b>每次 hello 都要重新 join</b>——
     * 不能只在启动时 join 一次。
     *
     * <p>403/401 说明 token 失效：{@code autoRefreshToken} 打开时 refresh（或重新认证）后重试一次；
     * 其它错误、或用户关掉了自动续期，直接抛。
     */
    public void join(final AuthSession authSession, final String serverId) throws YggdrasilException {
        joinAttempts.incrementAndGet();
        try {
            final AuthSession current = authSession == null ? getOrAuthenticate() : authSession;
            try {
                client().join(current, serverId);
                return;
            } catch (final YggdrasilException first) {
                if (!first.isAuthRejected() || !autoRefreshToken()) throw first;
                LOG().warn("external auth: join rejected ({}), renewing token", first.getMessage());
            }
            final AuthSession renewed = renew(current);
            client().join(renewed, serverId);
        } catch (final YggdrasilException e) {
            joinFailures.incrementAndGet();
            recordError(e);
            throw e;
        }
    }

    private boolean autoRefreshToken() {
        final ExternalAuthConfig config = config();
        return config != null && config.autoRefreshToken;
    }

    // ------------------------------------------------------------------
    // 身份对齐
    // ------------------------------------------------------------------

    /**
     * 插件加载时（登录之前）把 ZenithProxy 的离线身份改成配置里的账号。
     *
     * <p>必须在 {@code Proxy#logIn()} 之前执行：{@code Authenticator} 只在拉取
     * MinecraftProtocol 时读一次 config，之后再改对本次登录无效。
     */
    public void applyStartupIdentity() {
        if (!isActive()) return;
        final String username = config().username;
        final Config.Authentication authentication = CONFIG.authentication;
        boolean changed = false;
        if (authentication.accountType != Config.Authentication.AccountType.OFFLINE) {
            authentication.accountType = Config.Authentication.AccountType.OFFLINE;
            changed = true;
            LOG().info("external auth: accountType set to OFFLINE (Mojang login is bypassed)");
        }
        if (!username.equals(authentication.username)) {
            authentication.username = username;
            changed = true;
            LOG().info("external auth: username set to '{}'", username);
        }
        if (authentication.offlineUUID == null) {
            // 认证完成前先给一个稳定值，避免每次重连都换随机 UUID；
            // 真正的外部档案 UUID 会在认证成功后覆盖它。
            authentication.offlineUUID = offlineUuid(username);
            changed = true;
        }
        if (changed) saveConfigAsync();
    }

    /**
     * 认证成功后，用认证服务器返回的档案覆盖本地身份。
     *
     * <p>注意最终显示的身份仍由目标服返回的档案决定（{@code CLoginFinishedHandler}），
     * 这里只是保证登录完成前、以及下一次重连时用对名字和 UUID。
     */
    private void applyIdentity(final AuthSession authenticated) {
        final Config.Authentication authentication = CONFIG.authentication;
        boolean changed = false;
        if (authentication.accountType != Config.Authentication.AccountType.OFFLINE) {
            authentication.accountType = Config.Authentication.AccountType.OFFLINE;
            changed = true;
        }
        if (!authenticated.profileName().equals(authentication.username)) {
            authentication.username = authenticated.profileName();
            changed = true;
        }
        if (!authenticated.profileId().equals(authentication.offlineUUID)) {
            authentication.offlineUUID = authenticated.profileId();
            changed = true;
        }
        if (changed) saveConfigAsync();
    }

    /**
     * 官方离线 UUID 算法：{@code md5("OfflinePlayer:" + name)} 的 v3 UUID。
     */
    static UUID offlineUuid(final String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 后台预热：插件加载时就认证一次，把首次登录的延迟和配置错误提前暴露出来。
     */
    public void warmUpAsync() {
        if (!isActive()) return;
        EXECUTOR.execute(() -> {
            try {
                getOrAuthenticate();
            } catch (final Exception e) {
                // 不阻塞启动：真正的失败会在 hello 时带着上下文再报一次
                LOG().warn("external auth: warm-up failed: {}", e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------
    // 状态
    // ------------------------------------------------------------------

    private void recordError(final Throwable throwable) {
        lastError = throwable.getMessage();
        lastErrorAtMillis = System.currentTimeMillis();
    }

    public record Status(
        boolean enabled,
        boolean active,
        String problem,
        String apiBaseUrl,
        String username,
        boolean authenticated,
        String profileName,
        UUID profileId,
        long authenticatedAtMillis,
        long lastAuthAttemptMillis,
        long authCount,
        long joinAttempts,
        long joinFailures,
        String lastError,
        long lastErrorAtMillis
    ) {}

    public Status status() {
        final AuthSession current = session;
        return new Status(
            isEnabled(),
            isActive(),
            configurationProblem(),
            normalizedApiBaseUrl(),
            config() == null ? null : config().username,
            current != null,
            current == null ? null : current.profileName(),
            current == null ? null : current.profileId(),
            authenticatedAtMillis,
            lastAuthAttemptMillis,
            authCount.get(),
            joinAttempts.get(),
            joinFailures.get(),
            lastError,
            lastErrorAtMillis
        );
    }

    private static net.kyori.adventure.text.logger.slf4j.ComponentLogger LOG() {
        return ExternalAuthPlugin.LOG;
    }
}
