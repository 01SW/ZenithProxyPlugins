package ltd.ws01.zenithproxy.auth;

import java.util.Objects;
import java.util.UUID;

/**
 * 一次成功的外部认证结果。
 *
 * <p>{@code accessToken} 与目标服的 {@code serverId} 一起决定 {@code join} 能否通过；
 * {@code profileId} / {@code profileName} 是认证服务器认定的角色身份。
 *
 * <p>本对象<b>不可变</b>，refresh 会返回新实例，避免并发下拿到半更新的字段。
 */
public record AuthSession(
    String accessToken,
    String clientToken,
    UUID profileId,
    String profileName
) {
    public AuthSession {
        Objects.requireNonNull(accessToken, "accessToken");
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(profileName, "profileName");
    }

    /**
     * 日志 / 命令里显示的身份，不含 token。
     */
    public String describe() {
        return profileName + " (" + profileId + ")";
    }
}
