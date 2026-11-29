package net.fentbusgaming.localweather.weather;

/**
 * How high the storms reach, and what that means for someone above them.
 *
 * Every storm the mod draws hangs from one deck: the storm clouds sit around
 * y=170 and pile up to about y=191, which is also where the rain wall starts
 * falling from. Climb above that and the weather is underneath you, so the sky
 * overhead should be clear and nothing should be falling on you. Below the deck
 * nothing changes.
 *
 * Touches no Minecraft API, so every line and loader shares it.
 */
public final class StormAltitude {

    /** Top of the storm cloud deck, and where rain starts falling from. */
    public static final double STORM_CLOUD_TOP = 191.0;

    /**
     * The fade starts a little inside the top of the deck and finishes a short
     * climb above it, so flying up through the clouds clears the sky gradually
     * rather than all at once.
     */
    public static final double FADE_START = STORM_CLOUD_TOP - 4.0;
    public static final double FADE_END = STORM_CLOUD_TOP + 12.0;

    private StormAltitude() {}

    /**
     * How much of the local weather reaches the given height: 1 under the
     * storm deck, 0 once clear above it, and a smooth ramp in between.
     */
    public static float weatherVisibility(double y) {
        if (y <= FADE_START) return 1.0f;
        if (y >= FADE_END) return 0.0f;
        double t = (y - FADE_START) / (FADE_END - FADE_START);
        return (float) (1.0 - t * t * (3.0 - 2.0 * t));
    }

    /** Whether rain can fall at this height: not above the clouds it falls from. */
    public static boolean rainReaches(double y) {
        return y < STORM_CLOUD_TOP;
    }
}
