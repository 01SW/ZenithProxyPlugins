package ltd.ws01.zenithproxy.auth;

import com.zenith.util.config.Config;
import ltd.ws01.zenithproxy.ExternalAuthConfig;
import ltd.ws01.zenithproxy.ExternalAuthConfigLoader;
import ltd.ws01.zenithproxy.ExternalAuthConfigStore;
import ltd.ws01.zenithproxy.ExternalAuthEnv;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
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

    /** 密码环境变量：配置里留空时从这里取，避免明文写进配置文件。 */
    public static final String PASSWORD_ENV = "ZP_EXT_AUTH_PASSWORD";

    private final Object authLock = new Object();

    private volatile AuthSession session;
    private volatile long authenticatedAtMillis;
    private volatile long lastAuthAttemptMillis;
    private volatile long lastAuthLatencyMillis;

    private volatile long lastJoinAtMillis;
    private volatile long lastJoinLatencyMillis;

    private volatile String lastError;
    private volatile long lastErrorAtMillis;

    private final AtomicLong authCount = new AtomicLong();
    private final AtomicLong joinAttempts = new AtomicLong();
    private final AtomicLong joinFailures = new AtomicLong();

    private volatile YggdrasilClient client;
    private volatile String clientKey;

    private final TokenStore tokenStore = new TokenStore(TokenStore.defaultPath());

    /** 配置文件 + 环境变量覆盖后的有效配置；启动和 reload 时重建。 */
    private volatile ExternalAuthConfig effectiveConfig;
    private volatile List<String> activeEnvOverrides = List.of();

    /** 插件接管前的 ZenithProxy 身份，用于运行期关闭时恢复。 */
    private volatile boolean identitySnapshotTaken;
    private Config.Authentication.AccountType originalAccountType = Config.Authentication.AccountType.DEVICE_CODE;
    private String originalUsername = "Unknown";
    private UUID originalOfflineUUID;

    // ------------------------------------------------------------------
    // 配置
    // ------------------------------------------------------------------

    /**
     * 环境变量覆盖后的有效配置。<b>不会</b>把环境变量写回 JSON。
     */
    public ExternalAuthConfig config() {
        return effectiveConfig;
    }

    /** 磁盘上的原始配置（PluginManager 持有的实例）。 */
    public ExternalAuthConfig rawConfig() {
        return ExternalAuthPlugin.CONFIG;
    }

    /** 当前生效的环境变量名（不含值，用于日志 / status）。 */
    public List<String> envOverrides() {
        return activeEnvOverrides;
    }

    /**
     * 重建有效配置：读取 raw config 并应用 {@link ExternalAuthEnv} 覆盖。
     *
     * <p>在插件加载和 {@code extauth reload} 后调用；运行期环境变量不会变化，
     * 所以不需要每次请求都重算。
     */
    public void refreshEffectiveConfig() {
        final ExternalAuthConfig raw = rawConfig();
        if (raw == null) {
            effectiveConfig = null;
            activeEnvOverrides = List.of();
            return;
        }
        final ExternalAuthEnv.Result result = ExternalAuthEnv.applySystemEnv(raw);
        effectiveConfig = result.config();
        activeEnvOverrides = result.overridden();
        if (LOG() != null) {
            for (final String warning : result.warnings()) {
                LOG().warn("external auth: {}", warning);
            }
            if (!result.overridden().isEmpty()) {
                LOG().info("external auth: env overrides: {}", String.join(", ", result.overridden()));
            }
        }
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
        return configurationProblem(config());
    }

    /**
     * 对任意配置实例做同样的校验（{@code extauth reload} 在覆盖字段之前用它预检，
     * 避免一个笔误把当前可用的配置冲掉）。
     */
    static String configurationProblem(final ExternalAuthConfig config) {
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
        if (password(config) == null || password(config).isEmpty()) {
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
        return password(config());
    }

    private static String password(final ExternalAuthConfig config) {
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
        final long startNanos = System.nanoTime();
        try {
            final AuthSession authenticated = client().authenticate(username, password, config.clientToken);
            store(authenticated);
            applyIdentity(authenticated);
            persistToken(authenticated);
            this.lastAuthLatencyMillis = elapsedMillis(startNanos);
            LOG().info("external auth: authenticated as {} via {} ({}ms)",
                authenticated.describe(), client().getBaseUrl(), lastAuthLatencyMillis);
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
                persistToken(refreshed);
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
        tokenStore.delete();
    }

    /**
     * 从磁盘重新加载配置（{@code extauth reload}）。
     *
     * <p>与文件监听走同一条路径：校验 → 字段覆盖 → 失效 token（仅凭证变化时）→
     * 应用身份 → 后台认证。配置不完整时只记录原因，不影响代理继续运行。
     */
    public void reloadFromDisk() throws IOException {
        final Path path = ExternalAuthPlugin.CONFIG_STORE == null
            ? ExternalAuthConfigLoader.DEFAULT_PATH
            : ExternalAuthPlugin.CONFIG_STORE.path();
        applyConfig(ExternalAuthConfigLoader.read(path), "manual reload");
    }

    /**
     * 应用一份新配置（文件热重载 / 命令重载共用）。
     *
     * <p>预检失败时抛 {@link IOException} 且<b>不改动</b>当前配置——
     * 一个笔误不应该把正在工作的认证配置冲掉。禁用状态（{@code enabled=false}）不预检。
     *
     * @param fresh  新解析出的配置（不会被直接持有）
     * @param source 日志里的来源，例如 {@code "file change"} / {@code "manual reload"}
     */
    public synchronized void applyConfig(final ExternalAuthConfig fresh, final String source) throws IOException {
        Objects.requireNonNull(fresh, "fresh");
        final ExternalAuthConfig raw = rawConfig();
        if (raw == null) throw new IOException("plugin config is not loaded");

        // 先按「文件 + 环境变量」预检，写错字段不应该把当前可用的配置冲掉
        final ExternalAuthEnv.Result preview = ExternalAuthEnv.applySystemEnv(fresh);
        final String problem = configurationProblem(preview.config());
        if (preview.config().enabled && problem != null) {
            throw new IOException("refusing to apply unusable config: " + problem);
        }

        final boolean credentialsChanged = credentialsChanged(config(), preview.config());
        ExternalAuthConfigLoader.copyInto(raw, fresh);
        refreshEffectiveConfig();

        final ExternalAuthConfig effective = config();
        if (effective == null || !effective.enabled) {
            restoreOriginalIdentity();
            LOG().info("external auth: config reloaded ({}), plugin disabled", source);
            return;
        }
        if (credentialsChanged) {
            invalidate();
            LOG().info("external auth: config reloaded ({}), credentials changed; token cache discarded", source);
        } else {
            LOG().info("external auth: config reloaded ({})", source);
        }
        applyStartupIdentity();
        if (cachedSession() == null) restorePersistedToken();
        warmUpAsync();
    }

    /**
     * 运行期开关（{@code extauth on/off}）：改内存 → 立即落盘 → 按需应用。
     *
     * <p>关闭时只停止接管新登录，不删除 token；同时把 ZenithProxy 的
     * {@code authentication} 恢复成插件接管前的快照。
     *
     * @throws IOException 配置无法保存
     */
    public synchronized void setEnabled(final boolean enabled) throws IOException {
        final ExternalAuthConfig raw = rawConfig();
        if (raw == null) throw new IOException("plugin config is not loaded");
        if (raw.enabled == enabled) {
            refreshEffectiveConfig();
            return;
        }
        final ExternalAuthConfigStore store = ExternalAuthPlugin.CONFIG_STORE;
        if (store == null) throw new IOException("config store is not initialized");

        raw.enabled = enabled;
        store.save(raw);
        refreshEffectiveConfig();

        if (!enabled) {
            if (isEnabled()) {
                LOG().warn("external auth: JSON enabled=false but effective state is still enabled "
                    + "(check {} environment override)", ExternalAuthEnv.ENABLED);
                return;
            }
            restoreOriginalIdentity();
            LOG().info("external auth: disabled at runtime; new logins use ZenithProxy's built-in auth");
        } else if (!isEnabled()) {
            LOG().warn("external auth: JSON enabled=true but effective state is still disabled "
                + "(check {} environment override)", ExternalAuthEnv.ENABLED);
        } else {
            final String problem = configurationProblem();
            if (problem != null) {
                LOG().warn("external auth: enabled but not usable yet: {}", problem);
            } else {
                applyStartupIdentity();
                if (cachedSession() == null) restorePersistedToken();
                warmUpAsync();
                LOG().info("external auth: enabled at runtime");
            }
        }
    }

    /** token 缓存文件路径（日志 / status 使用）。 */
    public Path tokenPath() {
        return tokenStore.path();
    }

    /**
     * 只有会影响认证结果的字段变化才需要丢弃 token / 客户端缓存。
     * 单纯切换 {@code enabled}、改日志开关不应让用户重新认证。
     */
    private static boolean credentialsChanged(final ExternalAuthConfig before, final ExternalAuthConfig after) {
        if (before == null || after == null) return true;
        return !Objects.equals(before.apiBaseUrl, after.apiBaseUrl)
            || !Objects.equals(before.username, after.username)
            || !Objects.equals(before.password, after.password)
            || !Objects.equals(before.clientToken, after.clientToken)
            || before.httpTimeoutSeconds != after.httpTimeoutSeconds
            || before.useConnectionProxy != after.useConnectionProxy
            || before.persistToken != after.persistToken;
    }

    private YggdrasilClient client() throws YggdrasilException {
        final ExternalAuthConfig config = config();
        final ProxySettings proxy = proxySettings();
        final String key = config.apiBaseUrl + "|" + config.httpTimeoutSeconds
            + "|" + (proxy == null ? "direct" : proxy.cacheKey());
        YggdrasilClient current = client;
        if (current != null && key.equals(clientKey)) return current;
        synchronized (authLock) {
            if (client != null && key.equals(clientKey)) return client;
            try {
                client = new YggdrasilClient(config.apiBaseUrl, config.httpTimeoutSeconds, proxy);
                clientKey = key;
                return client;
            } catch (final IllegalArgumentException e) {
                throw new YggdrasilException(-1, "InvalidConfig", e.getMessage(), e);
            }
        }
    }

    // ------------------------------------------------------------------
    // 连接代理
    // ------------------------------------------------------------------

    /**
     * 认证请求应使用的代理；null = 直连。
     *
     * <p>只有插件配置 {@code useConnectionProxy=true} 且 ZenithProxy 的
     * {@code client.connectionProxy.enabled=true} 时才生效。
     */
    public ProxySettings proxySettings() {
        if (proxyProblem() != null) return null;
        final ExternalAuthConfig config = config();
        if (config == null || !config.useConnectionProxy) return null;
        final var proxy = CONFIG.client.connectionProxy;
        final ProxySettings.Type type = switch (proxy.type) {
            case HTTP -> ProxySettings.Type.HTTP;
            case SOCKS4 -> ProxySettings.Type.SOCKS4;
            case SOCKS5 -> ProxySettings.Type.SOCKS5;
        };
        try {
            return new ProxySettings(type, proxy.host.trim(), proxy.port,
                blankToNull(proxy.user), blankToNull(proxy.password));
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * {@code useConnectionProxy} 已开启但代理不可用的原因；正常/未启用时为 null。
     */
    public String proxyProblem() {
        final ExternalAuthConfig config = config();
        if (config == null || !config.useConnectionProxy) return null;
        final var proxy = CONFIG.client.connectionProxy;
        if (!proxy.enabled) {
            return "useConnectionProxy=true but client.connectionProxy.enabled=false; using direct connection";
        }
        if (proxy.host == null || proxy.host.isBlank() || proxy.port < 1 || proxy.port > 65535) {
            return "client.connectionProxy has invalid host/port (" + proxy.host + ":" + proxy.port + "); using direct connection";
        }
        return null;
    }

    /**
     * 代理配置能用、但存在限制的情况（用于启动时告警）。
     */
    public String proxyWarning() {
        final ProxySettings proxy = proxySettings();
        if (proxy != null && proxy.hasAuthentication()
            && (proxy.type() == ProxySettings.Type.SOCKS4 || proxy.type() == ProxySettings.Type.SOCKS5)) {
            return "SOCKS proxy authentication is not supported by the JDK transport; credentials will be ignored";
        }
        return null;
    }

    /** 状态展示：direct / HTTP host:port / SOCKS5 host:port。 */
    public String proxyDescription() {
        final ExternalAuthConfig config = config();
        if (config == null) return "-";
        if (!config.useConnectionProxy) return "direct";
        final ProxySettings proxy = proxySettings();
        if (proxy != null) return proxy.describe();
        final String problem = proxyProblem();
        return problem == null ? "direct" : "direct (" + problem + ")";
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
            final long startNanos = System.nanoTime();
            final AuthSession current = authSession == null ? getOrAuthenticate() : authSession;
            try {
                client().join(current, serverId);
                recordJoinSuccess(startNanos);
                return;
            } catch (final YggdrasilException first) {
                if (!first.isAuthRejected() || !autoRefreshToken()) throw first;
                LOG().warn("external auth: join rejected ({}), renewing token", first.getMessage());
            }
            final AuthSession renewed = renew(current);
            client().join(renewed, serverId);
            recordJoinSuccess(startNanos);
        } catch (final YggdrasilException e) {
            joinFailures.incrementAndGet();
            recordError(e);
            throw e;
        }
    }

    private void recordJoinSuccess(final long startNanos) {
        this.lastJoinAtMillis = System.currentTimeMillis();
        this.lastJoinLatencyMillis = elapsedMillis(startNanos);
    }

    private static long elapsedMillis(final long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private boolean autoRefreshToken() {
        final ExternalAuthConfig config = config();
        return config != null && config.autoRefreshToken;
    }

    // ------------------------------------------------------------------
    // token 落盘
    // ------------------------------------------------------------------

    /**
     * 启动时恢复上次的 accessToken，跳过 authenticate。
     *
     * <p>只有配置完整（能 refresh / 重新认证）时才恢复；文件名、API 地址、
     * 认证用户名或显式 clientToken 不匹配都会丢弃缓存，避免拿错账号的 token。
     */
    public void restorePersistedToken() {
        final ExternalAuthConfig config = config();
        if (config == null || !config.persistToken || !config.enabled) return;
        if (configurationProblem() != null) return;
        final String normalized = normalizedApiBaseUrl();
        if (normalized == null) return;
        try {
            final Optional<TokenStore.PersistedToken> loaded = tokenStore.load();
            if (loaded.isEmpty()) return;
            final TokenStore.PersistedToken token = loaded.get();
            final boolean clientTokenMismatch = config.clientToken != null && !config.clientToken.isBlank()
                && !config.clientToken.equals(token.clientToken());
            if (!normalized.equals(token.apiBaseUrl())
                || !Objects.equals(config.username, token.username())
                || clientTokenMismatch) {
                LOG().info("external auth: persisted token does not match current config, discarding");
                tokenStore.delete();
                return;
            }
            final AuthSession restored = token.toSession();
            synchronized (authLock) {
                this.session = restored;
                this.authenticatedAtMillis = token.authenticatedAtMillis() > 0
                    ? token.authenticatedAtMillis()
                    : System.currentTimeMillis();
            }
            applyIdentity(restored);
            LOG().info("external auth: restored persisted token for {} from {}", restored.describe(), tokenStore.path());
            if (tokenStore.hasInsecurePermissions()) {
                LOG().warn("external auth: {} is readable by other users; consider `chmod 600`", tokenStore.path());
            }
        } catch (final IOException e) {
            LOG().warn("external auth: failed to restore persisted token ({}), discarding", e.getMessage());
            tokenStore.delete();
        }
    }

    private void persistToken(final AuthSession session) {
        final ExternalAuthConfig config = config();
        if (config == null || !config.persistToken) return;
        final String normalized = normalizedApiBaseUrl();
        if (normalized == null) return;
        try {
            tokenStore.save(new TokenStore.PersistedToken(
                normalized,
                config.username,
                session.accessToken(),
                session.clientToken(),
                session.profileId(),
                session.profileName(),
                authenticatedAtMillis > 0 ? authenticatedAtMillis : System.currentTimeMillis()));
            if (tokenStore.hasInsecurePermissions()) {
                LOG().warn("external auth: {} is readable by other users; consider `chmod 600`", tokenStore.path());
            }
        } catch (final IOException e) {
            LOG().warn("external auth: failed to persist token: {}", e.getMessage());
        }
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
        captureIdentityOnce();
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
        captureIdentityOnce();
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
     * 第一次真正接管身份前，记下 ZenithProxy 原本的认证配置。
     *
     * <p>运行期 {@code extauth off} 时用它恢复，避免留下
     * {@code OFFLINE} + 外置角色名，导致内置认证也登不上。
     */
    private void captureIdentityOnce() {
        if (identitySnapshotTaken) return;
        synchronized (authLock) {
            if (identitySnapshotTaken) return;
            final Config.Authentication authentication = CONFIG.authentication;
            originalAccountType = authentication.accountType;
            originalUsername = authentication.username;
            originalOfflineUUID = authentication.offlineUUID;
            identitySnapshotTaken = true;
        }
    }

    /** 恢复插件接管前的身份；没有快照（从未接管过）时什么也不做。 */
    private void restoreOriginalIdentity() {
        final boolean changed;
        synchronized (authLock) {
            if (!identitySnapshotTaken) return;
            final Config.Authentication authentication = CONFIG.authentication;
            changed = authentication.accountType != originalAccountType
                || !Objects.equals(authentication.username, originalUsername)
                || !Objects.equals(authentication.offlineUUID, originalOfflineUUID);
            if (changed) {
                authentication.accountType = originalAccountType;
                authentication.username = originalUsername;
                authentication.offlineUUID = originalOfflineUUID;
            }
        }
        if (changed) {
            LOG().info("external auth: restored authentication identity (accountType={}, username='{}')",
                originalAccountType, originalUsername);
            saveConfigAsync();
        }
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value;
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
        long lastAuthLatencyMillis,
        long authCount,
        long joinAttempts,
        long joinFailures,
        long lastJoinAtMillis,
        long lastJoinLatencyMillis,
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
            lastAuthLatencyMillis,
            authCount.get(),
            joinAttempts.get(),
            joinFailures.get(),
            lastJoinAtMillis,
            lastJoinLatencyMillis,
            lastError,
            lastErrorAtMillis
        );
    }

    private static net.kyori.adventure.text.logger.slf4j.ComponentLogger LOG() {
        return ExternalAuthPlugin.LOG;
    }
}
