package com.example.carwithin;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NiuPacketWriterTest {
    @Test public void fragmentedWriteUsesOneWritePerPacketAndBatchUsesOne() throws Exception {
        List<byte[]> packets = Arrays.asList(
            new byte[]{1, 2}, new byte[]{3}, new byte[]{4, 5, 6});
        Counting first = new Counting();
        NiuPacketWriter.write(first, packets, true, 0, () -> false);
        Counting batch = new Counting();
        NiuPacketWriter.write(batch, packets, false, 0, () -> false);
        assertEquals(3, first.writes);
        assertEquals(1, batch.writes);
        assertArrayEquals(first.data.toByteArray(), batch.data.toByteArray());
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6}, first.data.toByteArray());
    }

    @Test public void cancellationStopsBetweenFragments() throws Exception {
        List<byte[]> packets = Arrays.asList(
            new byte[]{1, 2}, new byte[]{3}, new byte[]{4, 5, 6});
        Counting output = new Counting();
        AtomicInteger checks = new AtomicInteger();
        try {
            NiuPacketWriter.write(output, packets, true, 0, () -> checks.getAndIncrement() >= 2);
            org.junit.Assert.fail("cancelled writer must stop");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("停止"));
        }
        assertEquals(1, output.writes);
        assertArrayEquals(new byte[]{1, 2}, output.data.toByteArray());
    }

    @Test public void fragmentDelayIsOnlyAppliedBetweenPackets() throws Exception {
        List<byte[]> packets = Arrays.asList(new byte[]{1}, new byte[]{2}, new byte[]{3});
        Counting output = new Counting();
        long started = System.nanoTime();
        NiuPacketWriter.write(output, packets, true, 10, () -> false);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertEquals(3, output.writes);
        assertTrue("delay should run twice, not after the last packet: " + elapsedMs, elapsedMs >= 10);
        assertTrue("delay must stay bounded: " + elapsedMs, elapsedMs < 500);
    }

    private static final class Counting extends OutputStream {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        int writes;
        @Override public void write(int value) { writes++; data.write(value); }
        @Override public void write(byte[] value, int offset, int length) {
            writes++;
            data.write(value, offset, length);
        }
    }
}
