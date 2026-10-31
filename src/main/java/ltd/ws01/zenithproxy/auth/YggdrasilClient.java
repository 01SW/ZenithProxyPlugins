package ltd.ws01.zenithproxy.auth;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 极简 Yggdrasil / authlib-injector 客户端。
 *
 * <p>刻意<b>不依赖 ZenithProxy 的任何静态状态</b>（{@code Globals} 等）：
 * 这样它可以脱离代理进程被单元测试直接覆盖，而认证协议细节正是最容易出错的地方。
 *
 * <p>只实现本插件真正需要的三个接口：
 * <ul>
 *   <li>{@code POST {base}/authserver/authenticate} —— 用户名密码换 token</li>
 *   <li>{@code POST {base}/authserver/refresh} —— token 被拒后换新 token</li>
 *   <li>{@code POST {base}/sessionserver/session/minecraft/join} —— 把 serverId 绑定到 token</li>
 * </ul>
 *
 * 接口约定与服务端行为见 {@code docs/yggdrasil.md}。
 */
public final class YggdrasilClient {

    private static final String AUTH_PATH = "/authserver";
    private static final String SESSION_PATH = "/sessionserver";

    /** 解析错误响应时打印 body 的最大长度，避免把整页 HTML 灌进日志。 */
    private static final int MAX_BODY_IN_LOG = 200;

    private final String baseUrl;
    private final Duration requestTimeout;
    private final HttpClient http;

    /**
     * @param apiBaseUrl     authlib-injector 根地址，允许带尾部 {@code /}，
     *                       也允许误填成 {@code .../authserver}（会被自动去掉）
     * @param timeoutSeconds 单次请求超时（秒），至少 1 秒
     */
    public YggdrasilClient(final String apiBaseUrl, final int timeoutSeconds) {
        this.baseUrl = normalizeBaseUrl(apiBaseUrl);
        final int timeout = Math.max(1, timeoutSeconds);
        this.requestTimeout = Duration.ofSeconds(timeout);
        this.http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            // TCP 建连不该和整体超时混为一谈：认证服务器宕机时，3 秒连不上就足够判断了
            .connectTimeout(Duration.ofSeconds(Math.min(3, timeout)))
            .build();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * 校验并规范化 {@code apiBaseUrl}。
     *
     * <p>允许用户误把 {@code /authserver}、{@code /sessionserver} 或尾部斜杠一起填进来——
     * 这两种错误在配置里非常常见，而且现象都是 404，很难看出来。与其报错，
     * 不如自动纠正后继续。
     *
     * @throws IllegalArgumentException 地址为空、不是绝对 http(s) URL 或没有 host
     */
    public static String normalizeBaseUrl(final String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("apiBaseUrl is empty");
        }
        String url = raw.trim();
        // 顺序有讲究：先去掉尾部斜杠，才判断得出 /authserver 后缀
        url = stripTrailingSlashes(url);
        if (url.endsWith(AUTH_PATH)) {
            url = stripTrailingSlashes(url.substring(0, url.length() - AUTH_PATH.length()));
        } else if (url.endsWith(SESSION_PATH)) {
            url = stripTrailingSlashes(url.substring(0, url.length() - SESSION_PATH.length()));
        }
        if (url.isEmpty()) {
            throw new IllegalArgumentException("apiBaseUrl is empty after removing /authserver or /sessionserver");
        }
        final URI uri;
        try {
            uri = URI.create(url);
        } catch (final IllegalArgumentException e) {
            throw new IllegalArgumentException("apiBaseUrl is not a valid URL: " + raw);
        }
        final String scheme = uri.getScheme();
        if (!uri.isAbsolute() || scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("apiBaseUrl must be an absolute http(s) URL: " + raw);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("apiBaseUrl has no host: " + raw);
        }
        return url;
    }

    private static String stripTrailingSlashes(final String url) {
        String stripped = url;
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped;
    }

    /**
     * {@code POST /authserver/authenticate}。
     *
     * <p>请求里<b>必须带 {@code agent}</b>：Drasl 只有在收到 agent 时才填 {@code selectedProfile}，
     * 不带就会返回一个没有当前角色的响应（见 docs/yggdrasil.md §2.1）。
     */
    public AuthSession authenticate(final String username, final String password, final String clientToken) throws YggdrasilException {
        if (username == null || username.isBlank()) {
            throw new YggdrasilException(-1, "InvalidConfig", "username is empty", null);
        }
        if (password == null || password.isEmpty()) {
            throw new YggdrasilException(-1, "InvalidConfig", "password is empty", null);
        }

        final JsonObject body = new JsonObject();
        body.addProperty("username", username);
        body.addProperty("password", password);
        if (clientToken != null && !clientToken.isBlank()) {
            body.addProperty("clientToken", clientToken);
        }
        final JsonObject agent = new JsonObject();
        agent.addProperty("name", "Minecraft");
        agent.addProperty("version", 1);
        body.add("agent", agent);
        body.addProperty("requestUser", true);

        final HttpResponse<String> response = post(AUTH_PATH + "/authenticate", body);
        if (response.statusCode() != 200) {
            throw error("authenticate", response);
        }
        final JsonObject json = parseObject("authenticate", response);
        final String accessToken = string(json, "accessToken");
        if (accessToken == null || accessToken.isBlank()) {
            throw new YggdrasilException(200, "InvalidResponse",
                "authenticate response contains no accessToken: " + abbreviate(response.body()), null);
        }
        final JsonObject selected = object(json, "selectedProfile");
        if (selected == null) {
            throw new YggdrasilException(200, "ForbiddenOperationException",
                "authenticate succeeded but the server selected no profile"
                    + availableProfilesHint(json)
                    + ". Set `username` to the in-game character name, not the account username.",
                null);
        }
        final String profileName = string(selected, "name");
        final UUID profileId = parseUuid(string(selected, "id"), "authenticate");
        if (profileName == null || profileName.isBlank()) {
            throw new YggdrasilException(200, "InvalidResponse",
                "authenticate returned a profile without a name: " + abbreviate(response.body()), null);
        }
        final String returnedClientToken = string(json, "clientToken");
        return new AuthSession(
            accessToken,
            returnedClientToken == null || returnedClientToken.isBlank() ? clientToken : returnedClientToken,
            profileId,
            profileName
        );
    }

    /**
     * {@code POST /authserver/refresh}。
     *
     * <p>响应可能省略 {@code clientToken} / {@code selectedProfile}，
     * 这时沿用传入 session 的值——官方规范允许服务端省略。
     */
    public AuthSession refresh(final AuthSession current) throws YggdrasilException {
        if (current.clientToken() == null || current.clientToken().isBlank()) {
            throw new YggdrasilException(-1, "InvalidConfig",
                "cannot refresh a token without clientToken", null);
        }
        final JsonObject body = new JsonObject();
        body.addProperty("accessToken", current.accessToken());
        body.addProperty("clientToken", current.clientToken());

        final HttpResponse<String> response = post(AUTH_PATH + "/refresh", body);
        if (response.statusCode() != 200) {
            throw error("refresh", response);
        }
        final JsonObject json = parseObject("refresh", response);
        final String accessToken = string(json, "accessToken");
        if (accessToken == null || accessToken.isBlank()) {
            throw new YggdrasilException(200, "InvalidResponse",
                "refresh response contains no accessToken: " + abbreviate(response.body()), null);
        }
        final String returnedClientToken = string(json, "clientToken");
        final String clientToken = returnedClientToken == null || returnedClientToken.isBlank()
            ? current.clientToken()
            : returnedClientToken;
        final JsonObject selected = object(json, "selectedProfile");
        final String profileName;
        final UUID profileId;
        if (selected != null) {
            profileName = string(selected, "name");
            profileId = parseUuid(string(selected, "id"), "refresh");
        } else {
            profileName = current.profileName();
            profileId = current.profileId();
        }
        return new AuthSession(
            accessToken,
            clientToken,
            profileId,
            profileName == null || profileName.isBlank() ? current.profileName() : profileName
        );
    }

    /**
     * {@code POST /sessionserver/session/minecraft/join}。成功返回 204（也接受 200）。
     */
    public void join(final AuthSession session, final String serverId) throws YggdrasilException {
        final JsonObject body = new JsonObject();
        body.addProperty("accessToken", session.accessToken());
        // 带横线的 36 位形式，Drasl / 官方 sessionserver 都接受（docs/yggdrasil.md §3.1）
        body.addProperty("selectedProfile", session.profileId().toString());
        body.addProperty("serverId", serverId == null ? "" : serverId);

        final HttpResponse<String> response = post(SESSION_PATH + "/session/minecraft/join", body);
        final int status = response.statusCode();
        if (status == 204 || status == 200) {
            return;
        }
        throw error("join", response);
    }

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    private HttpResponse<String> post(final String path, final JsonObject body) throws YggdrasilException {
        final HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        } catch (final IllegalArgumentException e) {
            throw new YggdrasilException(-1, "InvalidUrl",
                "invalid URL: " + baseUrl + path, e);
        }
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (final HttpTimeoutException e) {
            throw new YggdrasilException(-1, "Timeout",
                "request to " + path + " timed out after " + requestTimeout.toSeconds() + "s", e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new YggdrasilException(-1, "Interrupted",
                "interrupted while calling " + path, e);
        } catch (final Exception e) {
            throw new YggdrasilException(-1, "Unreachable",
                "cannot reach " + baseUrl + " (" + rootMessage(e) + ")", e);
        }
    }

    /**
     * 把非 2xx 响应翻译成可读错误：优先用服务端的 {@code errorMessage}，
     * 拿不到再退回截断后的 body。
     */
    private YggdrasilException error(final String operation, final HttpResponse<String> response) {
        final JsonObject json = tryParseObject(response.body());
        final String errorCode = json == null ? null : string(json, "error");
        String detail = json == null ? null : firstNonBlank(
            string(json, "errorMessage"),
            string(json, "message"),
            string(json, "cause")
        );
        if (detail == null || detail.isBlank()) {
            detail = describeBody(response.body());
        }
        final StringBuilder message = new StringBuilder(operation)
            .append(" failed: HTTP ").append(response.statusCode());
        if (errorCode != null && !errorCode.isBlank()) {
            message.append(' ').append(errorCode);
        }
        if (detail != null && !detail.isBlank()) {
            message.append(": ").append(detail);
        }
        return new YggdrasilException(response.statusCode(), errorCode, message.toString(), null);
    }

    /**
     * HTML 响应几乎总是限流页或 {@code apiBaseUrl} 填错（打到了网站首页）。
     * 直接把整页 HTML 写进日志毫无用处，这里换成一句人能看懂的话。
     */
    private static String describeBody(final String body) {
        if (body == null || body.isBlank()) {
            return "empty response body";
        }
        final String trimmed = body.trim();
        if (trimmed.startsWith("<!DOCTYPE") || trimmed.startsWith("<html") || trimmed.startsWith("<HTML")) {
            return "the server returned an HTML page (rate limited, or apiBaseUrl points at the wrong address)";
        }
        return abbreviate(trimmed);
    }

    private static JsonObject parseObject(final String operation, final HttpResponse<String> response) throws YggdrasilException {
        final JsonObject json = tryParseObject(response.body());
        if (json == null) {
            throw new YggdrasilException(response.statusCode(), "InvalidResponse",
                operation + " returned a body that is not a JSON object: " + abbreviate(response.body()), null);
        }
        return json;
    }

    private static JsonObject tryParseObject(final String body) {
        if (body == null || body.isBlank()) return null;
        try {
            final JsonElement element = JsonParser.parseString(body);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (final JsonSyntaxException | IllegalStateException e) {
            return null;
        }
    }

    private static String string(final JsonObject json, final String key) {
        final JsonElement element = json.get(key);
        return element == null || element.isJsonNull() || !element.isJsonPrimitive() ? null : element.getAsString();
    }

    private static JsonObject object(final JsonObject json, final String key) {
        final JsonElement element = json.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static String availableProfilesHint(final JsonObject json) {
        final JsonElement element = json.get("availableProfiles");
        if (element == null || !element.isJsonArray()) return "";
        final JsonArray array = element.getAsJsonArray();
        final List<String> names = new ArrayList<>(array.size());
        for (final JsonElement profile : array) {
            if (profile.isJsonObject()) {
                final String name = string(profile.getAsJsonObject(), "name");
                if (name != null) names.add(name);
            }
        }
        return names.isEmpty() ? "" : " (available profiles: " + String.join(", ", names) + ")";
    }

    private static UUID parseUuid(final String id, final String operation) throws YggdrasilException {
        if (id == null || id.isBlank()) {
            throw new YggdrasilException(200, "InvalidResponse",
                operation + " response contains a profile without an id", null);
        }
        final String hex = id.trim().replace("-", "");
        if (hex.length() != 32) {
            throw new YggdrasilException(200, "InvalidResponse",
                operation + " returned an invalid profile UUID: " + id, null);
        }
        try {
            return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16)
                + "-" + hex.substring(16, 20) + "-" + hex.substring(20));
        } catch (final IllegalArgumentException e) {
            throw new YggdrasilException(200, "InvalidResponse",
                operation + " returned an invalid profile UUID: " + id, e);
        }
    }

    private static String firstNonBlank(final String... values) {
        for (final String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }

    private static String rootMessage(final Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        final String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static String abbreviate(final String body) {
        if (body == null) return "";
        final String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= MAX_BODY_IN_LOG
            ? oneLine
            : oneLine.substring(0, MAX_BODY_IN_LOG) + "…";
    }
}
