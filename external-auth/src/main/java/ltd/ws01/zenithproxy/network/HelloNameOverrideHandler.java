package ltd.ws01.zenithproxy.network;

import com.zenith.network.client.ClientSession;
import com.zenith.network.codec.PacketHandler;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;
import ltd.ws01.zenithproxy.auth.AuthSession;
import ltd.ws01.zenithproxy.auth.AuthSessionManager;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundHelloPacket;

/**
 * 用外部认证服务器的档案名改写 {@link ServerboundHelloPacket}。
 *
 * <p>目标服收到 hello 后会用这个<b>名字</b>去问自己的 sessionserver {@code hasJoined}。
 * 而 ZenithProxy 的 {@code MinecraftProtocol} 是在 {@code logIn()} 时用
 * {@code CONFIG.authentication.username} 构造的——插件加载之后才有机会认证并知道真实角色名。
 * 一旦配置里的 {@code username} 和角色名不一致（例如填了账户用户名），
 * 服务端就会用错误的名字查档案，随后以 "Failed to verify username" 踢人。
 *
 * <p>这个 handler 在发出 hello 之前把名字换成认证服务器认定的值，把这类配置错误挡在登录之前。
 * 它是最后一道保险：正常情况下 {@link AuthSessionManager#applyIdentity} 已经把 config 改对了。
 */
public class HelloNameOverrideHandler implements PacketHandler<ServerboundHelloPacket, ClientSession> {

    @Override
    public ServerboundHelloPacket apply(final ServerboundHelloPacket packet, final ClientSession session) {
        final AuthSessionManager auth = ExternalAuthPlugin.AUTH;
        if (auth == null || !auth.isActive()) return packet;

        final AuthSession cached = auth.cachedSession();
        if (cached == null) return packet;              // 还没认证完，用 config 里的名字先发
        if (cached.profileName().equals(packet.getUsername())) return packet;

        ExternalAuthPlugin.LOG.info(
            "external auth: hello username overridden '{}' -> '{}'",
            packet.getUsername(), cached.profileName());
        return new ServerboundHelloPacket(cached.profileName(), cached.profileId());
    }
}
