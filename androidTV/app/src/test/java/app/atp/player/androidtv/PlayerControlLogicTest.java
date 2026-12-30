package app.atp.player.androidtv;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlayerControlLogicTest {

    @Test
    public void scrubAccelerationMatchesAppleTvSteps() {
        assertEquals(15_000L, PlayerScreen.computeScrubDeltaMs(1, true));
        assertEquals(15_000L, PlayerScreen.computeScrubDeltaMs(3, true));
        assertEquals(30_000L, PlayerScreen.computeScrubDeltaMs(4, true));
        assertEquals(30_000L, PlayerScreen.computeScrubDeltaMs(7, true));
        assertEquals(60_000L, PlayerScreen.computeScrubDeltaMs(8, true));
        assertEquals(-60_000L, PlayerScreen.computeScrubDeltaMs(10, false));
    }

    @Test
    public void clampSeekTargetNeverOvershootsOrGoesNegative() {
        assertEquals(0L, PlayerScreen.clampSeekTargetMs(-5000L, 600_000L));
        assertEquals(599_000L, PlayerScreen.clampSeekTargetMs(620_000L, 600_000L));
        assertEquals(120_000L, PlayerScreen.clampSeekTargetMs(120_000L, 600_000L));
    }

    @Test
    public void formatPlaybackClockAndHeadlineMatchAppleTvStyle() {
        assertEquals("00:08", PlayerScreen.formatPlaybackClock(8_000L));
        assertEquals("12:02", PlayerScreen.formatPlaybackClock(722_000L));
        assertEquals("1:05:09", PlayerScreen.formatPlaybackClock(3_909_000L));
        assertEquals("猎魔人第三季 · 第1集", PlayerScreen.formatHeadline("猎魔人第三季", "第1集"));
        assertEquals("汪汪队之小砾与工程家族 · 第 1 季 · 第1集",
                PlayerScreen.formatHeadline("汪汪队之小砾与工程家族", "第 1 季", "第1集"));
        assertEquals("汪汪队立大功第十二季英语 · 第3集",
                PlayerScreen.formatHeadline("汪汪队立大功第十二季英语", "第 12 季", "第3集"));
        assertEquals("以他人之名", PlayerScreen.formatHeadline("以他人之名", "正片"));
        assertEquals("4K", PlayerScreen.formatResolutionBadge(3840, 2160));
        assertEquals("1080P", PlayerScreen.formatResolutionBadge(1920, 1080));
        assertEquals("720P", PlayerScreen.formatResolutionBadge(1280, 720));
    }

    @Test
    public void nearEndGuardProtectsAgainstLateNetworkErrors() {
        assertTrue(PlayerScreen.isNearEnd(712_000L, 712_000L, 720_000L));
        assertTrue(PlayerScreen.isNearEnd(699_000L, 699_000L, 720_000L));
        assertFalse(PlayerScreen.isNearEnd(300_000L, 300_000L, 720_000L));
    }
}
