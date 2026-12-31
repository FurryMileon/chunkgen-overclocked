package io.github.furrymileon.overclocked.chunky;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkyServerTest {
    @Test void onlineWindowFollowsTheMachineAndRetreatsOnLongTicks() {
        int window = 50;
        for (int tick = 0; tick < 60; tick++) window = ChunkyServer.resize(window, 300, 5_000_000);
        assertEquals(1024, window);
        assertEquals(1024, ChunkyServer.resize(window, 300, 30_000_000));
        assertEquals(512, window = ChunkyServer.resize(window, 300, 45_000_000));
        // Fifteen chunks per tick keep at most eight ticks of work ahead of a player.
        assertEquals(120, window = ChunkyServer.resize(window, 15, 5_000_000));
        // Nothing finishes while existing chunks are skipped, but Chunky's own window remains.
        assertEquals(50, window = ChunkyServer.resize(window, 0, 5_000_000));
        for (int tick = 0; tick < 20; tick++) window = ChunkyServer.resize(window, 15, 200_000_000);
        assertEquals(4, window);
        assertEquals(5, ChunkyServer.resize(window, 15, 5_000_000));
    }
}
