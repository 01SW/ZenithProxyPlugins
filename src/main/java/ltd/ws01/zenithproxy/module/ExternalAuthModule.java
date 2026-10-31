package ltd.ws01.zenithproxy.module;

import com.zenith.module.api.Module;
import com.zenith.network.codec.PacketHandlerCodec;
import com.zenith.network.codec.PacketHandlerStateCodec;
import ltd.ws01.zenithproxy.network.HelloProbeHandler;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundHelloPacket;

/**
 * 注册 LOGIN 阶段的 client codec。
 *
 * <p>方向说明：这里的 "client" 指 <b>代理 → 目标服务器</b> 这一侧，
 * 与 {@code com.zenith.network.client.ClientSession} 对应。
 *
 * <p><b>为什么 {@link #enabledSetting()} 恒为 true</b>：
 * codec 是在 {@code Module#enable()} 里注册的。模块一旦被禁用，codec 就不会注册，
 * 外置登录会"静默消失"——现象是无缘无故在登录时被 {@code AUTH_REQUIRED} 断开，
 * 与账号密码错误难以区分。所以这里刻意不接配置开关。
 */
public class ExternalAuthModule extends Module {

    @Override
    public boolean enabledSetting() {
        return true;
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("external-auth")     // 必须全局唯一
            .setPriority(10)            // > 0，才能排在内置 client codec（优先级 0）之前
            .state(ProtocolState.LOGIN, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundHelloPacket.class, new HelloProbeHandler())
                .build())
            .build();
    }

    // Module#enable() 的调用顺序是：registerClientPacketHandlerCodec() → 注册进 registry → onEnable()。
    // 所以这两条日志出现时，codec 一定已经挂上了。缺了它们，就说明模块没被启用——这是排查
    // "外置登录为什么不生效" 的第一个岔路口，必须可见。
    @Override
    public void onEnable() {
        info("client codec 'external-auth' registered (priority 10, LOGIN)");
    }

    @Override
    public void onDisable() {
        info("client codec 'external-auth' unregistered");
    }
}
