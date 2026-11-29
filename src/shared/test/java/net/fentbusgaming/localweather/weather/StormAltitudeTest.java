package net.fentbusgaming.localweather.weather;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StormAltitudeTest {

    @Test
    void fullWeatherBelowTheDeck() {
        assertEquals(1.0f, StormAltitude.weatherVisibility(64));
        assertEquals(1.0f, StormAltitude.weatherVisibility(170));
        assertEquals(1.0f, StormAltitude.weatherVisibility(StormAltitude.FADE_START));
    }

    @Test
    void clearSkyAboveTheDeck() {
        assertEquals(0.0f, StormAltitude.weatherVisibility(StormAltitude.FADE_END));
        assertEquals(0.0f, StormAltitude.weatherVisibility(256));
        assertEquals(0.0f, StormAltitude.weatherVisibility(320));
    }

    @Test
    void fadesSmoothlyWhileClimbingThrough() {
        float previous = 1.0f;
        for (double y = StormAltitude.FADE_START; y <= StormAltitude.FADE_END; y += 0.5) {
            float v = StormAltitude.weatherVisibility(y);
            assertTrue(v <= previous, "visibility must not rise while climbing, at y=" + y);
            assertTrue(v >= 0.0f && v <= 1.0f);
            previous = v;
        }
        double mid = (StormAltitude.FADE_START + StormAltitude.FADE_END) / 2.0;
        assertEquals(0.5f, StormAltitude.weatherVisibility(mid), 1e-6f);
    }

    @Test
    void rainStopsAtTheCloudTop() {
        assertTrue(StormAltitude.rainReaches(100));
        assertTrue(StormAltitude.rainReaches(190.9));
        assertFalse(StormAltitude.rainReaches(StormAltitude.STORM_CLOUD_TOP));
        assertFalse(StormAltitude.rainReaches(250));
    }
}
