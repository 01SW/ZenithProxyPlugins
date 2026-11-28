package ltd.ws01.zenithproxy.network;

import com.zenith.feature.api.sessionserver.SessionServerApi;
import com.zenith.network.client.ClientSession;
import com.zenith.network.codec.PacketHandler;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;
import ltd.ws01.zenithproxy.auth.AuthSession;
import ltd.ws01.zenithproxy.auth.AuthSessionManager;
import ltd.ws01.zenithproxy.auth.YggdrasilException;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundHelloPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundKeyPacket;

import javax.crypto.SecretKey;

import static com.zenith.Globals.EXECUTOR;

/**
 * 接管 LOGIN 阶段的 {@link ClientboundHelloPacket}，用外部认证服务器完成 {@code join}。
 *
 * <p>三条分支：
 * <ol>
 *   <li><b>插件未启用 / 未配置</b>：原样返回，交回内置 {@code CHelloHandler}
 *       （在线目标服会得到上游自己的 {@code AUTH_REQUIRED} 断开，行为和没装插件一致）</li>
 *   <li><b>目标服不要求认证</b>（{@code shouldAuthenticate=false}，离线模式服）：
 *       原样返回，上游能自己走完密钥交换（{@code CHelloHandler} 的离线分支），
 *       这里重复实现只会多一处出 bug 的地方</li>
 *   <li><b>需要认证</b>：自己算 sharedSecret、向外部 sessionserver {@code join}、
 *       发送 {@link ServerboundKeyPacket} 并启用加密，然后返回 {@code null}
 *       <b>短路</b>内置 handler（{@code CodecRegistry#handleInbound} 遇 null 即 break），
 *       内置的 Mojang join 永远不会执行</li>
 * </ol>
 *
 * <p>为什么必须挂在<b>每一次</b> hello 上：AES secret 每次连接都会重新生成，
 * {@code serverId} hash 因此每次都不同，所以每次重连都要重新 {@code join}。
 */
public class ExternalAuthHelloHandler implements PacketHandler<ClientboundHelloPacket, ClientSession> {

    @Override
    public ClientboundHelloPacket apply(final ClientboundHelloPacket packet, final ClientSession session) {
        final AuthSessionManager auth = ExternalAuthPlugin.AUTH;
        if (auth == null) return packet;

        final boolean probe = ExternalAuthPlugin.CONFIG != null && ExternalAuthPlugin.CONFIG.logLoginPackets;
        final boolean active = auth.isActive();
        if (probe) {
            ExternalAuthPlugin.LOG.info(
                "[hello] shouldAuthenticate={} serverIdLen={} challengeLen={} externalAuth={}",
                packet.isShouldAuthenticate(),
                packet.getServerId() == null ? -1 : packet.getServerId().length(),
                packet.getChallenge() == null ? -1 : packet.getChallenge().length,
                active ? "takeover" : "passthrough");
        }

        // 不满足接管条件：让上游按原样处理
        if (!active) return packet;
        if (!packet.isShouldAuthenticate()) return packet;

        final SecretKey key = SessionServerApi.INSTANCE.generateClientKey();
        if (key == null) {
            ExternalAuthPlugin.LOG.error("external auth: failed to generate AES key");
            session.disconnect("External auth failed: could not generate secret key.");
            return null;
        }

        final String serverId = packet.getServerId();
        // 认证 + join 都是阻塞 HTTP，必须离开 netty event loop
        EXECUTOR.execute(() -> {
            try {
                final AuthSession authSession = auth.getOrAuthenticate();
                final String sharedSecret = SessionServerApi.INSTANCE.getSharedSecret(
                    serverId, packet.getPublicKey(), key);
                auth.join(authSession, sharedSecret);
                session.send(
                    new ServerboundKeyPacket(packet.getPublicKey(), key, packet.getChallenge()),
                    f -> session.enableEncryption(key));
                ExternalAuthPlugin.LOG.debug("external auth: joined as {} to {}",
                    authSession.describe(), session.getRemoteAddress());
            } catch (final YggdrasilException e) {
                ExternalAuthPlugin.LOG.error("external auth failed for {}: {}",
                    session.getRemoteAddress(), e.getMessage());
                // 预期内的失败（密码错 / token 被拒 / 服务器不可达）：只断开并给出原因，
                // 不附异常堆栈，避免把一段网络异常刷成"插件崩了"
                session.disconnect("External auth failed: " + e.getMessage());
            } catch (final Exception e) {
                ExternalAuthPlugin.LOG.error("external auth failed unexpectedly for {}: {}",
                    session.getRemoteAddress(), e.toString(), e);
                session.disconnect("External auth failed: " + e, e);
            }
        });
        // 短路内置 CHelloHandler：Mojang join 不会再执行
        return null;
    }
}
