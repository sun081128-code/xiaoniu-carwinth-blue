package com.example.carwithin;
import org.junit.Test;
import static org.junit.Assert.*;

public class FramePacingTest {
    @Test public void cadenceFollowsConfiguredFps() {
        assertEquals(33,FramePacing.intervalMs(30));assertEquals(50,FramePacing.intervalMs(20));
        assertEquals(100,FramePacing.intervalMs(10));assertEquals(200,FramePacing.intervalMs(5));
    }
    @Test public void decodingTimeIsSubtractedFromInterval() {
        assertEquals(23,FramePacing.delayMs(100,110,30));
        assertEquals(30,FramePacing.delayMs(100,120,20));
    }
    @Test public void slowDecodingDoesNotQueueCatchupBurst() {
        assertEquals(1,FramePacing.delayMs(100,180,30));
    }
    @Test public void captureFitsOutputWhileCropKeepsOversampling() {
        assertEquals(848,FramePacing.captureEdge(StreamProfile.defaults()));
        assertEquals(1280,FramePacing.captureEdge(new StreamProfile(848,480,30,1500000,0,StreamProfile.Scale.CROP)));
    }
    @Test(expected=IllegalArgumentException.class) public void invalidFpsRejected() {FramePacing.intervalMs(0);}
    @Test public void lateFreshFrameIsNotHeldBehindAnUnnecessaryDuplicate() {
        // Last submit 100ms, next slot 150ms, new video picture arrives at 158ms.
        assertFalse(FramePacing.shouldSubmit(150,150,100,false,20));
        assertTrue(FramePacing.shouldSubmit(158,150,100,true,20));
    }
    @Test public void freshFramesStillRespectConfiguredMaximumRate() {
        assertFalse(FramePacing.shouldSubmit(132,133,100,true,30));
        assertTrue(FramePacing.shouldSubmit(133,133,100,true,30));
    }
    @Test public void staticAndPausedPicturesStillGetPeriodicFrames() {
        assertFalse(FramePacing.shouldSubmit(199,150,100,false,20));
        assertTrue(FramePacing.shouldSubmit(200,150,100,false,20));
        assertFalse(FramePacing.shouldSubmit(499,300,100,false,5));
        assertTrue(FramePacing.shouldSubmit(500,300,100,false,5));
    }
    @Test public void schedulerJitterDoesNotAccumulateIntoLostFrames() {
        long due=0;
        for(int frame=0;frame<20;frame++)due=FramePacing.nextDeadline(due+2,due,20);
        assertEquals(1000,due); // Adding the period to "now" would drift to 1040ms.
    }
    @Test public void longStallReanchorsWithoutCatchupBurst() {
        assertEquals(550,FramePacing.nextDeadline(500,100,20));
    }
    @Test public void slightlyLateFreshFrameKeepsNextRegularSlot() {
        assertEquals(200,FramePacing.nextDeadline(158,150,20));
    }
    @Test public void niuCadenceSupportsRealSixtyFpsWithoutSeventeenMillisecondDrift() {
        assertEquals(16_666_666L,FramePacing.niuIntervalNanos(60));
        long due=0;
        for(int frame=0;frame<60;frame++)due=FramePacing.niuNextDeadline(due,due,60);
        assertEquals(999_999_960L,due); // 60 × 16.666666 ms, not 60 × 17 ms.
    }
    @Test public void niuFreshFramesUseNanoDeadlinesAndRespectRate() {
        long due=0;
        assertTrue(FramePacing.niuShouldSubmit(due,due,0,-1,true,false,2000,true));
        due=FramePacing.niuNextDeadline(due,due,60);
        assertFalse(FramePacing.niuShouldSubmit(due-1,due,0,0,true,false,2000,true));
        assertTrue(FramePacing.niuShouldSubmit(due,due,16,0,true,false,2000,true));
    }
    @Test public void niuStaticPicturesOnlySendKeepaliveOrForcedRefresh() {
        assertFalse(FramePacing.niuShouldSubmit(100_000_000L,0,100,0,false,false,2000,true));
        assertTrue(FramePacing.niuShouldSubmit(2100_000_000L,0,2100,0,false,false,2000,true));
        assertTrue(FramePacing.niuShouldSubmit(20_000_000L,0,20,0,false,true,2000,true));
        assertTrue(FramePacing.niuShouldSubmit(0,0,0,-1,false,false,2000,true));
        assertFalse(FramePacing.niuShouldSubmit(0,0,0,-1,false,false,2000,false));
    }
    @Test public void niuStallReanchorsWithoutCatchupBurst() {
        long due=0;
        long now=500_000_000L;
        long next=FramePacing.niuNextDeadline(now,due,60);
        assertEquals(now+16_666_666L,next);
    }
    @Test public void niuAutoAndMotionRefreshHelpersMatchIosWindows() {
        assertFalse(FramePacing.niuAutoRefreshDue(1000,0,0));
        assertFalse(FramePacing.niuAutoRefreshDue(2999,0,3000));
        assertTrue(FramePacing.niuAutoRefreshDue(3000,0,3000));
        assertFalse(FramePacing.niuMotionSettled(1299,1000,-10000));
        assertTrue(FramePacing.niuMotionSettled(1300,1000,-10000));
        assertFalse(FramePacing.niuMotionSettled(1800,1000,1200));
        assertTrue(FramePacing.niuMotionSettled(2000,1000,1200));
    }
    @Test(expected=IllegalArgumentException.class) public void niuRateStillRejectsAboveSixty() {
        FramePacing.niuIntervalNanos(61);
    }
}
