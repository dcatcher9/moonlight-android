package com.limelight.sbs;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ClientSbsGpuTimerTest {
    @Test
    public void unavailableQueriesAreDroppedWithoutBlocking() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1);

        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MODEL_INPUT));
        timer.end();
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MATCHED_COLOR));
        timer.end();
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.DEPTH_PROFILE));
        timer.end();
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.SBS_COMPOSE));
        timer.end();
        assertFalse(timer.begin(ClientSbsGpuTimer.Stage.MODEL_INPUT));

        gl.completeAll(1_250_000);
        timer.poll();
        ClientSbsGpuTimer.Snapshot model =
                timer.drain(ClientSbsGpuTimer.Stage.MODEL_INPUT);
        assertEquals(1L, model.samples);
        assertEquals(1.25f, model.averageMs(), 0.001f);
    }

    @Test
    public void disjointSamplesAreDiscardedAfterTheyDrain() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1);

        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MODEL_INPUT));
        timer.end();
        gl.disjoint = true;
        timer.poll();
        gl.disjoint = false;
        gl.completeAll(2_000_000);
        timer.poll();

        assertEquals(0L, timer.drain(ClientSbsGpuTimer.Stage.MODEL_INPUT).samples);
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MODEL_INPUT));
    }

    @Test
    public void unsignedResultRetainsFullNanosecondRange() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1);

        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.SBS_COMPOSE));
        timer.end();
        gl.completeAll(3_000_000_000L);
        timer.poll();

        ClientSbsGpuTimer.Snapshot output =
                timer.drain(ClientSbsGpuTimer.Stage.SBS_COMPOSE);
        assertEquals(3_000_000_000L, output.totalNs);
    }

    @Test
    public void depthQueriesKeepTheirOwnResultsBetweenRasterStages() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1);
        ClientSbsGpuTimer.Stage[] stages = ClientSbsGpuTimer.Stage.values();
        long[] elapsedNs = {1_420_000L, 180_000L, 125L, 740_000L};
        for (int i = 0; i < stages.length; i++) {
            assertTrue(timer.begin(stages[i]));
            assertFalse("Only one elapsed-time query can be active",
                    timer.begin(ClientSbsGpuTimer.Stage.DEPTH_PROFILE));
            timer.end();
            gl.completeAll(elapsedNs[i]);
        }
        timer.poll();
        for (int i = 0; i < stages.length; i++) {
            ClientSbsGpuTimer.Snapshot snapshot = timer.drain(stages[i]);
            assertEquals(1L, snapshot.samples);
            assertEquals(elapsedNs[i], snapshot.totalNs);
            assertEquals(0L, timer.drain(stages[i]).samples);
        }

        // A driver-reported zero is still an available sample, not an unused stage.
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.DEPTH_PROFILE));
        timer.end();
        gl.completeAll(0L);
        timer.poll();
        ClientSbsGpuTimer.Snapshot zero = timer.drain(ClientSbsGpuTimer.Stage.DEPTH_PROFILE);
        assertEquals(1L, zero.samples);
        assertEquals(0L, zero.totalNs);
    }

    @Test
    public void timestampSamplesFlushComputeBoundariesAndReadBoth64BitResults() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1, 53, false);
        ClientSbsGpuTimer.Stage stage = ClientSbsGpuTimer.Stage.MODEL_INPUT;
        assertTrue(timer.begin(stage));
        timer.end();
        assertEquals(java.util.Arrays.asList("flush", "timestamp", "flush", "timestamp"), gl.calls);
        assertFalse(timer.begin(stage));
        int start = gl.issued.remove();
        int end = gl.issued.remove();
        long gpuClockNs = 5_123_456_789_123L;
        gl.results.put(end, gpuClockNs + 1_234_567L);
        timer.poll();
        assertEquals(0, gl.timestampReads);
        assertEquals(0L, timer.drain(stage).samples);
        gl.results.put(start, gpuClockNs);
        timer.poll();
        assertEquals(2, gl.timestampReads);
        assertEquals(1_234_567L, timer.drain(stage).totalNs);
    }

    @Test
    public void timestampSamplesHandleCounterWrapAndDiscardDisjointIntervals() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1, 53, false);
        ClientSbsGpuTimer.Stage stage = ClientSbsGpuTimer.Stage.DEPTH_PROFILE;
        assertTrue(timer.begin(stage));
        timer.end();
        gl.results.put(gl.issued.remove(), (1L << 53) - 500L);
        gl.results.put(gl.issued.remove(), 900L);
        timer.poll();
        assertEquals(1_400L, timer.drain(stage).totalNs);

        assertTrue(timer.begin(stage));
        timer.end();
        gl.disjoint = true;
        timer.poll();
        gl.disjoint = false;
        gl.results.put(gl.issued.remove(), 10_000L);
        gl.results.put(gl.issued.remove(), 80_000L);
        timer.poll();
        assertEquals(0L, timer.drain(stage).samples);
        assertEquals(2, gl.timestampReads);
    }

    @Test
    public void matchedColorKeepsElapsedTimingBetweenTimestampStages() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1, 53, false);
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MATCHED_COLOR));
        timer.end();
        assertTrue(gl.calls.isEmpty());
        int color = gl.issued.remove();

        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.DEPTH_PROFILE));
        timer.end();
        int depthStart = gl.issued.remove();
        int depthEnd = gl.issued.remove();

        gl.results.put(color, 460_000L);
        gl.results.put(depthStart, 5_000_000L);
        gl.results.put(depthEnd, 5_300_000L);
        timer.poll();
        assertEquals(460_000L, timer.drain(ClientSbsGpuTimer.Stage.MATCHED_COLOR).totalNs);
        assertEquals(300_000L, timer.drain(ClientSbsGpuTimer.Stage.DEPTH_PROFILE).totalNs);
        assertEquals(2, gl.timestampReads);
    }

    @Test
    public void missingComputeTimingStillMeasuresMatchedColor() {
        FakeGl gl = new FakeGl();
        ClientSbsGpuTimer timer = new ClientSbsGpuTimer(gl, 1, 0, true);
        assertFalse(timer.begin(ClientSbsGpuTimer.Stage.MODEL_INPUT));
        assertFalse(timer.begin(ClientSbsGpuTimer.Stage.DEPTH_PROFILE));
        assertFalse(timer.begin(ClientSbsGpuTimer.Stage.SBS_COMPOSE));
        assertTrue(timer.begin(ClientSbsGpuTimer.Stage.MATCHED_COLOR));
        timer.end();
        gl.completeAll(180_000L);
        timer.poll();
        assertEquals(180_000L, timer.drain(ClientSbsGpuTimer.Stage.MATCHED_COLOR).totalNs);
    }

    private static final class FakeGl implements ClientSbsGpuTimer.GlApi {
        private static final int QUERY_AVAILABLE = 0x8867;
        private int nextId = 1;
        private int activeId;
        private final ArrayDeque<Integer> issued = new ArrayDeque<>();
        private final Map<Integer, Long> results = new HashMap<>();
        final java.util.List<String> calls = new java.util.ArrayList<>();
        int timestampReads;
        boolean disjoint;

        @Override
        public String extensions() {
            return "GL_EXT_disjoint_timer_query";
        }

        @Override
        public void genQueries(int count, int[] ids) {
            for (int i = 0; i < count; i++) {
                ids[i] = nextId++;
            }
        }

        @Override
        public void deleteQueries(int count, int[] ids) {
        }

        @Override
        public void beginQuery(int target, int id) {
            activeId = id;
        }

        @Override
        public void endQuery(int target) {
            issued.add(activeId);
            activeId = 0;
        }

        @Override
        public int getQueryObject(int id, int property) {
            if (property == QUERY_AVAILABLE) {
                return results.containsKey(id) ? 1 : 0;
            }
            return results.get(id).intValue();
        }

        @Override
        public int getQueryTarget(int target, int property) {
            return 64;
        }

        @Override
        public int getInteger(int property) {
            return disjoint ? 1 : 0;
        }

        @Override
        public void flush() {
            calls.add("flush");
        }

        @Override
        public void timestamp(int id) {
            calls.add("timestamp");
            issued.add(id);
            results.remove(id);
        }

        @Override
        public long getTimestamp(int id) {
            timestampReads++;
            return results.get(id);
        }

        void completeAll(long elapsedNs) {
            while (!issued.isEmpty()) {
                results.put(issued.remove(), elapsedNs);
            }
        }
    }
}
