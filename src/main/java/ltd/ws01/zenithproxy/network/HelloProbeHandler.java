package ltd.ws01.zenithproxy.network;

import com.zenith.network.client.ClientSession;
import com.zenith.network.codec.PacketHandler;
import ltd.ws01.zenithproxy.ExternalAuthPlugin;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundHelloPacket;

/**
 * LOGIN 阶段 {@link ClientboundHelloPacket} 探针。
 *
 * <p>当前只记录信息，然后<b>原样返回数据包</b>，交由内置 {@code CHelloHandler} 继续处理，
 * 不改变任何行为。它的作用是验证 codec 注册链路（优先级、状态、拦截时机）确实成立，
 * 是 {@code docs/design.md} 中"步骤 2：spike"的产物。
 *
 * <p><b>真正接管认证时</b>，这个 handler 会改为：
 * <ol>
 *   <li>若 {@code !packet.isShouldAuthenticate()}（离线目标服）—— 继续原样放行，交给上游；</li>
 *   <li>否则在 {@code EXECUTOR} 上算出 sharedSecret、向外部认证服务器 {@code join}、
 *       发送 {@code ServerboundKeyPacket}、{@code enableEncryption}，然后返回 {@code null}
 *       以<b>短路</b>内置 handler（{@code CodecRegistry#handleInbound} 遇 null 即 break）。</li>
 * </ol>
 */
public class HelloProbeHandler implements PacketHandler<ClientboundHelloPacket, ClientSession> {

    @Override
    public ClientboundHelloPacket apply(final ClientboundHelloPacket packet, final ClientSession session) {
        if (ExternalAuthPlugin.CONFIG != null && ExternalAuthPlugin.CONFIG.logLoginPackets) {
            final byte[] challenge = packet.getChallenge();
            ExternalAuthPlugin.LOG.info(
                "[probe] ClientboundHello: shouldAuthenticate={} serverIdLen={} challengeLen={}",
                packet.isShouldAuthenticate(),
                packet.getServerId() == null ? -1 : packet.getServerId().length(),
                challenge == null ? -1 : challenge.length);
        }
        // 原样放行：让内置 CHelloHandler 照常完成密钥交换。
        return packet;
    }
}
