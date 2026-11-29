package ltd.ws01.zenithproxy.raid;

import com.zenith.mc.item.ItemRegistry;
import net.kyori.adventure.text.Component;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 只测纯函数（不碰 CACHE），bossbar 的 raid 标题判定是补给中止的核心条件。
 */
class RaidUtilTest {

    @Test
    void recognizesRaidBossBar() {
        assertTrue(RaidUtil.isRaidTitle(Component.translatable("event.minecraft.raid")));
    }

    @Test
    void ignoresRaidVictoryBossBar() {
        assertFalse(RaidUtil.isRaidTitle(Component.translatable("event.minecraft.raid.victory")));
    }

    @Test
    void recognizesNestedRaidComponent() {
        final Component nested = Component.empty()
            .append(Component.text("prefix "))
            .append(Component.translatable("event.minecraft.raid"));
        assertTrue(RaidUtil.isRaidTitle(nested));
    }

    @Test
    void ignoresUnrelatedComponent() {
        assertFalse(RaidUtil.isRaidTitle(Component.text("hello")));
    }

    @Test
    void recognizesSwordAndArmorAsGear() {
        assertTrue(RaidUtil.isGear(new ItemStack(ItemRegistry.NETHERITE_SWORD.id(), 1)));
        assertTrue(RaidUtil.isGear(new ItemStack(ItemRegistry.DIAMOND_HELMET.id(), 1)));
        assertFalse(RaidUtil.isGear(new ItemStack(ItemRegistry.DIAMOND.id(), 1)));
        assertFalse(RaidUtil.isGear(null));
    }
}
