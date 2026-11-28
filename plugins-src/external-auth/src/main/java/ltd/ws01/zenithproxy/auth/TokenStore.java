package ltd.ws01.zenithproxy.auth;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import ltd.ws01.zenithproxy.BuildConstants;
import ltd.ws01.zenithproxy.suite.config.PluginPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * accessToken 的磁盘缓存（{@code config/<plugin-id>/token.json}）。
 *
 * <p>文件里是<b>明文 bearer token</b>，拿到它等价于拿到该账号的 {@code join} 能力，
 * 因此保存时尽可能设置 0600 权限，并且提供 {@link #hasInsecurePermissions()} 供上层告警。
 *
 * <p>文件格式带 {@code version}，格式变化时旧文件会被当成不可用并删除，而不是崩溃。
 * 所有解析错误都以 {@link IOException} 抛出，由上层决定"删掉并重新认证"。
 */
public final class TokenStore {

    private static final int VERSION = 1;
    private static final Gson GSON = new Gson();

    /** 新路径：{@code config/<plugin-id>/token.json}。 */
    public static Path defaultPath() {
        return PluginPaths.tokenFile(BuildConstants.PLUGIN_ID);
    }

    /** 0.6.0 及以前的路径，只用于一次性迁移（{@code plugins/config/<id>-token.json}）。 */
    public static Path legacyPath() {
        return Path.of("plugins", "config", BuildConstants.PLUGIN_ID + "-token.json");
    }

    public record PersistedToken(
        String apiBaseUrl,
        String username,
        String accessToken,
        String clientToken,
        UUID profileId,
        String profileName,
        long authenticatedAtMillis
    ) {
        public PersistedToken {
            Objects.requireNonNull(apiBaseUrl, "apiBaseUrl");
            Objects.requireNonNull(username, "username");
            Objects.requireNonNull(accessToken, "accessToken");
            Objects.requireNonNull(profileId, "profileId");
            Objects.requireNonNull(profileName, "profileName");
        }

        public AuthSession toSession() {
            return new AuthSession(accessToken, clientToken, profileId, profileName);
        }
    }

    private final Path path;

    public TokenStore(final Path path) {
        this.path = Objects.requireNonNull(path, "path");
    }

    public Path path() {
        return path;
    }

    /**
     * @return 文件不存在时为空；文件损坏 / 版本不支持 / 缺字段时抛 {@link IOException}
     */
    public Optional<PersistedToken> load() throws IOException {
        if (!Files.isRegularFile(path)) return Optional.empty();
        final JsonObject json;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            final JsonElement element = JsonParser.parseReader(reader);
            if (!element.isJsonObject()) {
                throw new IOException("token file is not a JSON object: " + path);
            }
            json = element.getAsJsonObject();
        } catch (final JsonSyntaxException | IllegalStateException e) {
            throw new IOException("invalid JSON in " + path + ": " + e.getMessage(), e);
        }

        final int version = intValue(json, "version", -1);
        if (version != VERSION) {
            throw new IOException("unsupported token file version " + version + " in " + path);
        }
        final String apiBaseUrl = string(json, "apiBaseUrl");
        final String username = string(json, "username");
        final String accessToken = string(json, "accessToken");
        final String profileName = string(json, "profileName");
        if (isBlank(apiBaseUrl) || isBlank(username) || isBlank(accessToken) || isBlank(profileName)) {
            throw new IOException("token file is missing required fields: " + path);
        }
        final UUID profileId = parseUuid(string(json, "profileId"));
        final String clientToken = string(json, "clientToken");
        final long authenticatedAt = longValue(json, "authenticatedAt", 0L);
        return Optional.of(new PersistedToken(
            apiBaseUrl, username, accessToken, clientToken, profileId, profileName, authenticatedAt));
    }

    /**
     * 原子写入（临时文件 + move），并尽可能设置 0600。
     */
    public void save(final PersistedToken token) throws IOException {
        Objects.requireNonNull(token, "token");
        final Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        final JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        json.addProperty("apiBaseUrl", token.apiBaseUrl());
        json.addProperty("username", token.username());
        json.addProperty("accessToken", token.accessToken());
        if (token.clientToken() != null) json.addProperty("clientToken", token.clientToken());
        json.addProperty("profileId", token.profileId().toString());
        json.addProperty("profileName", token.profileName());
        json.addProperty("authenticatedAt", token.authenticatedAtMillis());

        final Path temp = Files.createTempFile(parent, "external-auth-token", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(json, writer);
            }
            restrictPermissions(temp);
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            restrictPermissions(path);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public void delete() {
        try {
            Files.deleteIfExists(path);
        } catch (final IOException ignored) {
            // 删不掉不影响登录；下次保存会覆盖
        }
    }

    /**
     * 文件存在且 group/other 可读可写。用于在日志里提醒用户 chmod 600。
     * 非 POSIX 文件系统返回 false。
     */
    public boolean hasInsecurePermissions() {
        if (!Files.isRegularFile(path)) return false;
        try {
            final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            return permissions.contains(PosixFilePermission.GROUP_READ)
                || permissions.contains(PosixFilePermission.GROUP_WRITE)
                || permissions.contains(PosixFilePermission.OTHERS_READ)
                || permissions.contains(PosixFilePermission.OTHERS_WRITE);
        } catch (final UnsupportedOperationException | IOException e) {
            return false;
        }
    }

    private void restrictPermissions(final Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (final UnsupportedOperationException | IOException ignored) {
            // Windows / 非 POSIX 文件系统：只能依赖目录权限
        }
    }

    private static UUID parseUuid(final String value) throws IOException {
        if (isBlank(value)) throw new IOException("token file is missing profileId");
        final String hex = value.trim().replace("-", "");
        if (hex.length() != 32) throw new IOException("token file has invalid profileId: " + value);
        try {
            return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-"
                + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20));
        } catch (final IllegalArgumentException e) {
            throw new IOException("token file has invalid profileId: " + value, e);
        }
    }

    private static String string(final JsonObject json, final String key) {
        final JsonElement element = json.get(key);
        return element == null || element.isJsonNull() || !element.isJsonPrimitive()
            ? null
            : element.getAsString();
    }

    private static int intValue(final JsonObject json, final String key, final int defaultValue) {
        final JsonElement element = json.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) return defaultValue;
        try {
            return element.getAsInt();
        } catch (final NumberFormatException | UnsupportedOperationException e) {
            return defaultValue;
        }
    }

    private static long longValue(final JsonObject json, final String key, final long defaultValue) {
        final JsonElement element = json.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) return defaultValue;
        try {
            return element.getAsLong();
        } catch (final NumberFormatException | UnsupportedOperationException e) {
            return defaultValue;
        }
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }
}
