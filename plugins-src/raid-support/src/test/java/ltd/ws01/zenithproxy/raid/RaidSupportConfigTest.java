package ltd.ws01.zenithproxy.raid;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置默认值、热重载覆盖与数值夹取。
 */
class RaidSupportConfigTest {

    @Test
    void defaultsAreSane() {
        final RaidSupportConfig config = new RaidSupportConfig();
        config.normalize();

        assertTrue(config.enabled);
        assertTrue(config.deathRecovery.enabled);
        assertTrue(config.potionRestock.enabled);
        assertTrue(config.raidSpot.enabled);
        assertEquals(-121563, config.raidSpot.x);
        assertEquals(36, config.raidSpot.y);
        assertEquals(82291, config.raidSpot.z);
        assertFalse(config.stash.enabled);
        assertEquals(2, config.potionRestock.minPotions);
        assertEquals(6, config.potionRestock.withdrawSlots);
        assertEquals(15, config.deathRecovery.pathTimeoutSeconds);
    }

    @Test
    void copyIntoKeepsTargetInstanceAndCopiesNestedValues() {
        final RaidSupportConfig target = new RaidSupportConfig();
        target.stash.x = 1;
        target.stash.y = 2;
        target.stash.z = 3;
        target.stash.enabled = true;

        final RaidSupportConfig source = new RaidSupportConfig();
        source.enabled = false;
        source.deathRecovery.collectTicks = 80;
        source.potionRestock.minPotions = 5;
        source.stash.enabled = false;
        source.stash.x = 100;
        source.stash.y = 70;
        source.stash.z = -20;

        RaidSupportConfig.copyInto(target, source);

        assertFalse(target.enabled);
        assertEquals(80, target.deathRecovery.collectTicks, "nested config should be replaced");
        assertEquals(5, target.potionRestock.minPotions);
        assertEquals(100, target.stash.x);
        assertEquals(70, target.stash.y);
        assertEquals(-20, target.stash.z);
        assertFalse(target.stash.enabled);
    }

    @Test
    void nullNestedSectionsFallBackToDefaults() {
        final RaidSupportConfig target = new RaidSupportConfig();
        final RaidSupportConfig source = new RaidSupportConfig();
        source.deathRecovery = null;
        source.potionRestock = null;
        source.stash = null;

        RaidSupportConfig.copyInto(target, source);

        assertNotNull(target.deathRecovery);
        assertNotNull(target.potionRestock);
        assertNotNull(target.stash);
        assertTrue(target.deathRecovery.enabled);
        assertTrue(target.potionRestock.enabled);
        assertFalse(target.stash.enabled);
    }

    @Test
    void normalizeClampsInvalidNumbers() {
        final RaidSupportConfig config = new RaidSupportConfig();
        config.deathRecovery.pathTimeoutSeconds = 0;
        config.deathRecovery.collectTicks = -1;
        config.deathRecovery.retries = -5;
        config.potionRestock.withdrawSlots = 0;
        config.potionRestock.openTimeoutTicks = 0;
        config.potionRestock.closeTimeoutTicks = -10;

        config.normalize();

        assertEquals(1, config.deathRecovery.pathTimeoutSeconds);
        assertEquals(0, config.deathRecovery.collectTicks);
        assertEquals(0, config.deathRecovery.retries);
        assertEquals(1, config.potionRestock.withdrawSlots);
        assertEquals(1, config.potionRestock.openTimeoutTicks);
        assertEquals(1, config.potionRestock.closeTimeoutTicks);
    }

    @Test
    void raidSpotCopiesAndClampsTolerance() {
        final RaidSupportConfig target = new RaidSupportConfig();
        final RaidSupportConfig source = new RaidSupportConfig();
        source.raidSpot.enabled = true;
        source.raidSpot.x = 10;
        source.raidSpot.y = 20;
        source.raidSpot.z = 30;
        source.raidSpot.tolerance = 0.01;

        RaidSupportConfig.copyInto(target, source);

        assertTrue(target.raidSpot.enabled);
        assertEquals(10, target.raidSpot.x);
        assertEquals(20, target.raidSpot.y);
        assertEquals(30, target.raidSpot.z);
        assertEquals(0.25, target.raidSpot.tolerance);
    }

    @Test
    void copyIntoNormalizesAfterCopy() {
        final RaidSupportConfig target = new RaidSupportConfig();
        final RaidSupportConfig source = new RaidSupportConfig();
        source.potionRestock.withdrawSlots = -3;

        RaidSupportConfig.copyInto(target, source);

        assertEquals(1, target.potionRestock.withdrawSlots);
    }
}
