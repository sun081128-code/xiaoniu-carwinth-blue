package com.example.carwithin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class NiuAutoFrameRateScheduleTest {
    @Test public void idleStaysAtTen() {
        NiuAutoFrameRateSchedule schedule = new NiuAutoFrameRateSchedule();
        assertEquals(10, schedule.target(0));
        assertEquals(10, schedule.record(false, 100));
        assertEquals(10, schedule.target(10_000));
    }

    @Test public void oneChangeTargetsThirty() {
        NiuAutoFrameRateSchedule schedule = new NiuAutoFrameRateSchedule();
        assertEquals(30, schedule.record(true, 100));
        assertEquals(30, schedule.target(199));
    }

    @Test public void fourChangesWithinGapTargetSixty() {
        NiuAutoFrameRateSchedule schedule = new NiuAutoFrameRateSchedule();
        assertEquals(30, schedule.record(true, 0));
        assertEquals(30, schedule.record(true, 100));
        assertEquals(30, schedule.record(true, 200));
        assertEquals(60, schedule.record(true, 300));
        assertEquals(60, schedule.target(450));
    }

    @Test public void changesSeparatedByMoreThanGapRestartTheBurst() {
        NiuAutoFrameRateSchedule schedule = new NiuAutoFrameRateSchedule();
        schedule.record(true, 0);
        schedule.record(true, 100);
        schedule.record(true, 200);
        assertEquals(30, schedule.record(true, 400));
        assertEquals(30, schedule.record(true, 500));
        assertEquals(30, schedule.record(true, 600));
        assertEquals(60, schedule.record(true, 700));
    }

    @Test public void highHoldDecaysToThirtyThenIdle() {
        NiuAutoFrameRateSchedule schedule = new NiuAutoFrameRateSchedule();
        schedule.record(true, 0);
        schedule.record(true, 50);
        schedule.record(true, 100);
        schedule.record(true, 150);
        assertEquals(60, schedule.target(300));
        assertEquals(30, schedule.target(400));
        assertEquals(30, schedule.target(700));
        assertEquals(10, schedule.target(800));
    }

    @Test public void capNeverExceedsResolvedSourceOrSixty() {
        assertEquals(30, NiuAutoFrameRateSchedule.capped(60, 30));
        assertEquals(10, NiuAutoFrameRateSchedule.capped(10, 30));
        assertEquals(60, NiuAutoFrameRateSchedule.capped(60, 120));
        assertEquals(1, NiuAutoFrameRateSchedule.capped(60, 0));
    }
}
