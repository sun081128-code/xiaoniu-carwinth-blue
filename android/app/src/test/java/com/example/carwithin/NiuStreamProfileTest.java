package com.example.carwithin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class NiuStreamProfileTest {
    @Test public void niuProfilesAcceptSixtyFpsAndSixMbps() {
        StreamProfile standard = new StreamProfile(800, 480, 60, 6_000_000, 0,
            StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80, StreamProfile.Transport.NIU_TCP);
        StreamProfile nx2025 = new StreamProfile(800, 480, 60, 6_000_000, 0,
            StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80, StreamProfile.Transport.NIU_NX2025_TCP);
        assertEquals(60, standard.fps());
        assertEquals(6_000_000, nx2025.bitrate());
        assertEquals(standard, StreamProfile.decode(standard.encode()));
        assertEquals(nx2025, StreamProfile.decode(nx2025.encode()));
    }

    @Test public void niuProfilesAcceptTheNewSettingsFloor() {
        StreamProfile profile = new StreamProfile(800, 480, 13, 400_000, 0,
            StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80, StreamProfile.Transport.NIU_TCP);
        assertEquals(400_000, profile.bitrate());
    }

    @Test public void nonNiuProfilesKeepTheThirtyFpsCeiling() {
        assertThrows(IllegalArgumentException.class, () -> new StreamProfile(800, 480, 31, 2_000_000, 0,
            StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80, StreamProfile.Transport.DIRECT));
        assertEquals(31, new StreamProfile(848, 480, 30, 1_500_000, 0,
            StreamProfile.Scale.FIT).avcLevel());
    }

    @Test public void niuProfilesStillRejectAboveSixty() {
        assertThrows(IllegalArgumentException.class, () -> new StreamProfile(800, 480, 61, 6_000_000, 0,
            StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80, StreamProfile.Transport.NIU_TCP));
    }

    @Test public void standardNiuPresetsDefaultToSixtyFpsAndSixMbps() {
        StreamProfile profile = StreamProfile.niu(800, 480);
        assertEquals(60, profile.fps());
        assertEquals(6_000_000, profile.bitrate());
        assertEquals(StreamProfile.Transport.NIU_TCP, profile.transport());
        assertEquals(StreamProfile.Scale.FIT, profile.scale());
    }

    @Test public void timestampTransportIsAvailableOnEveryNiuSize() {
        for (int[] size : new int[][]{{800, 480}, {800, 336}, {480, 192}, {1024, 600}}) {
            StreamProfile profile = new StreamProfile(size[0], size[1], 60, 6_000_000, 0,
                StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80,
                StreamProfile.Transport.NIU_NX2025_TCP);
            assertEquals(StreamProfile.Transport.NIU_NX2025_TCP, profile.transport());
            assertEquals(profile, StreamProfile.decode(profile.encode()));
            assertTrue(profile.label().contains("时间戳分片"));
        }
    }

    @Test public void timestampCountdownTransportIsAvailableOnEveryNiuSize() {
        for (int[] size : new int[][]{{800, 480}, {800, 336}, {480, 192}, {1024, 600}}) {
            StreamProfile profile = new StreamProfile(size[0], size[1], 60, 6_000_000, 0,
                StreamProfile.Scale.FIT, StreamProfile.Codec.H264, 80,
                StreamProfile.Transport.NIU_TIMESTAMP_COUNTDOWN_TCP);
            assertEquals(StreamProfile.Transport.NIU_TIMESTAMP_COUNTDOWN_TCP, profile.transport());
            assertEquals(profile, StreamProfile.decode(profile.encode()));
            assertTrue(profile.label().contains("倒计数"));
            assertTrue(profile.niuTcp());
        }
    }

    @Test public void niuLevelsGrowWithResolutionAndFrameRateIncludingFourTwo() {
        assertEquals(30, StreamProfile.avcLevelForNiu(800, 480, 13));
        assertEquals(31, StreamProfile.avcLevelForNiu(800, 480, 30));
        assertEquals(32, StreamProfile.avcLevelForNiu(1024, 600, 60));
        assertEquals(40, StreamProfile.avcLevelForNiu(1920, 1080, 30));
        assertEquals(42, StreamProfile.avcLevelForNiu(1920, 1080, 60));
    }
}
