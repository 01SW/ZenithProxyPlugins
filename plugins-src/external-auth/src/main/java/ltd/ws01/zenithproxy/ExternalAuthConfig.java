package ltd.ws01.zenithproxy;

/**
 * 插件配置，序列化为 {@code config/external-auth/config.json}（GSON）。
 *
 * <p>路径由 {@code PluginPaths} 统一约定；保存走 {@code JsonConfigFile}（原子写 + 0600）。
 *
 * <p>字段全部为基础类型，避免自定义序列化器。
 *
 * <p><b>密码</b>：本文件是明文。建议把 {@code password} 留空，
 * 改用环境变量 {@code ZP_EXT_AUTH_PASSWORD}（见 {@code docs/design.md}）。
 */
public class ExternalAuthConfig {

    /**
     * 总开关。关闭时插件完全不介入登录流程，ZenithProxy 保持原有认证行为。
     *
     * <p>运行期可改文件（自动热重载）或用 {@code extauth on/off}；
     * 关闭时会把 {@code CONFIG.authentication} 恢复成插件接管前的快照。
     */
    public boolean enabled = true;

    /**
     * authlib-injector 兼容的 API 根地址，不含 {@code /authserver} 或 {@code /sessionserver}。
     *
     * <p>Drasl 典型值：{@code https://drasl.example.com/authlib-injector}
     *
     * <p>尾部斜杠、误填的 {@code /authserver} 会被自动纠正；协议必须是 http(s)。
     */
    public String apiBaseUrl = "";

    /**
     * 认证用的角色名，或账户用户名。
     *
     * <p>注意：多角色账户必须填<b>角色名</b>——Drasl 只在账户恰好只有一个角色时
     * 才按用户名自动选中。认证成功后插件会用服务端返回的真实角色名覆盖
     * {@code config.json} 里的 {@code authentication.username}，所以这里填错也能自愈，
     * 但第一次登录会多一次请求。
     */
    public String username = "";

    /** 认证密码。留空则回退到环境变量 {@code ZP_EXT_AUTH_PASSWORD}。 */
    public String password = "";

    /** 固定复用的 clientToken，可留空。留空时每次认证由服务端生成，本次进程内仍可 refresh。 */
    public String clientToken = "";

    /** 单次 HTTP 请求超时（秒）。join 发生在登录关键路径上，不宜过长。 */
    public int httpTimeoutSeconds = 10;

    /**
     * join 被服务端以 401/403 拒绝时，是否自动 refresh（失败再完整认证）并重试一次。
     *
     * <p>超时 / 5xx <b>不会</b>触发重试：那只会把"认证服务器挂了"变成"登录超时"，
     * 让问题更难定位（见 docs/design.md §6.1）。
     */
    public boolean autoRefreshToken = true;

    /**
     * 是否把 accessToken 持久化到 {@code config/external-auth/token.json}（权限 0600）。
     *
     * <p>作用是重启后跳过 authenticate 直接恢复会话；文件里是明文 bearer token，
     * 拿到它等价于拿到该账号的 join 能力。不需要的话设 {@code false}。
     */
    public boolean persistToken = true;

    /**
     * 认证 HTTP 是否跟随 ZenithProxy 的 {@code client.connectionProxy} 设置
     * （支持 SOCKS5 / SOCKS4 / HTTP）。
     *
     * <p>只有同时满足 `client.connectionProxy.enabled=true` 才会生效。
     */
    public boolean useConnectionProxy = false;

    /** 是否在日志中打印捕获到的 LOGIN 阶段 hello 包，用于联调。 */
    public boolean logLoginPackets = true;
}
