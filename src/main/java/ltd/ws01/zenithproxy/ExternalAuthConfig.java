package ltd.ws01.zenithproxy;

/**
 * 插件配置，序列化为 {@code plugins/config/external-auth.json}（GSON）。
 *
 * <p>字段全部为基础类型，避免自定义序列化器。
 *
 * <p><b>密码</b>：本文件是明文。建议把 {@code password} 留空，
 * 改用环境变量 {@code ZP_EXT_AUTH_PASSWORD}（见 {@code docs/design.md}）。
 */
public class ExternalAuthConfig {

    /** 总开关。关闭时插件完全不介入登录流程。 */
    public boolean enabled = true;

    /**
     * authlib-injector 兼容的 API 根地址，不含 {@code /authserver} 或 {@code /sessionserver}。
     *
     * <p>Drasl 典型值：{@code https://drasl.example.com/authlib-injector}
     */
    public String apiBaseUrl = "";

    /**
     * 认证用的角色名，或账户用户名。
     *
     * <p>注意：多角色账户必须填<b>角色名</b>——Drasl 只在账户恰好只有一个角色时
     * 才按用户名自动选中。
     */
    public String username = "";

    /** 认证密码。留空则回退到环境变量 {@code ZP_EXT_AUTH_PASSWORD}。 */
    public String password = "";

    /** 固定复用的 clientToken，可留空。留空时每次认证由服务端生成，登录态无法复用。 */
    public String clientToken = "";

    /** 单次 HTTP 请求超时（秒）。join 发生在登录关键路径上，不宜过长。 */
    public int httpTimeoutSeconds = 10;

    /** 是否在日志中打印捕获到的 LOGIN 阶段 hello 包，用于联调。 */
    public boolean logLoginPackets = true;
}
