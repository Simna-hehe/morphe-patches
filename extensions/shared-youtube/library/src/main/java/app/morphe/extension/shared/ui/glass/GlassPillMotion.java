/*
 * Copyright 2026 Morphe.
 * Ported from HushGram (github.com/SysAdminDoc/HushGram).
 *
 * The selection pill's motion (the travel spring, the held lift, the acceleration squash and the glass-to-flat
 * hand-off, with their constants) follows BitChord's GlassPillMotion (GPL-3.0), itself ported from
 * liquid_glass_easy's LiquidGlassAnimatedNavBar and LiquidGlassLensMotion
 * (pub.dev/packages/liquid_glass_easy, 4.3.4), Copyright (c) 2025 Ahmed Gamil, MIT License.
 */

package app.morphe.extension.shared.ui.glass;

import java.util.ArrayList;

/**
 * The bevelled glass look's selected tab indicator physics.
 * <p>
 * A tap lifts the pill at once: it inflates past the bar on two under-damped springs, one per axis, so it overshoots
 * its raised size and rebounds, and it stays up for the whole journey. The travel is its own spring. Once the pill has
 * landed ({@link #HANDOVER_START} of the way) the lift is let go, so it deflates where it stands, dipping a little under
 * its resting size and back. A drag is the same lift held open by a finger. Its drawn place is differentiated twice
 * each frame: it stretches wide and flat as it launches and squashes narrow and tall as it brakes. The glass is a
 * third, faster spring, and {@link #glassPresence} sheds it from the landing. Once nothing is left, {@link #isFlat}.
 * <p>
 * Places are the pill's middle in the bar's pixels; [density] turns them into dp for the squash.
 */
final class GlassPillMotion {

    private static final double TRAVEL_STIFFNESS = 280.0;
    private static final double TRAVEL_DAMPING = 31.4;
    /** Damping ratio 0.6 across, 0.7 down, so width overshoots a shade further. */
    private static final double LIFT_STIFFNESS = 250.0;
    private static final double LIFT_DAMPING_X = 19.0;
    private static final double LIFT_DAMPING_Y = 22.1;
    /** Critically damped and four times as stiff: the glass is on long before the size settles. */
    private static final double MATERIAL_STIFFNESS = 1000.0;
    private static final double MATERIAL_DAMPING = 63.3;
    private static final double HANDOVER_START = 0.92;
    private static final double HANDOVER_TAU = 0.09;
    private static final double GLASS_RETURN_TAU = 0.05;
    private static final double FOLLOW_TAU = 0.05;
    private static final double SIGN_TAU = 0.25;

    private final float density;

    float position;
    float liftX, liftY, material, deviation, glassPresence;
    boolean isFlat = true;
    boolean dragging;
    /** Where the pill is headed, or NaN before it's placed. */
    double target = Double.NaN;

    private double travelPos, travelVel, travelTarget, travelFrom;
    private boolean travelActive;
    private boolean lifted;
    private double liftXPos, liftXVel, liftYPos, liftYVel, liftPos, liftVel;
    private double dragTarget, dragFollow;
    private double travelSign, travelSignEased;
    private double handover = 1.0;
    private double squash;
    private final Squash squashModel = new Squash();
    private long lastFrame = -1;

    GlassPillMotion(float density) {
        this.density = Math.max(0.5f, density);
    }

    /** Places the pill on [x] at rest, with no travel and no lift. */
    void snapTo(double x) {
        target = x;
        travelPos = travelTarget = travelFrom = x;
        travelVel = 0;
        travelActive = false;
        dragging = false;
        lifted = false;
        liftXPos = liftXVel = liftYPos = liftYVel = liftPos = liftVel = 0;
        handover = 1.0;
        squash = 0;
        squashModel.stop();
        travelSign = travelSignEased = 0;
        lastFrame = -1;
        publish();
        isFlat = true;
    }

    /** A tab was chosen: travel to [x], lifted. */
    void animateTo(double x) {
        if (Double.isNaN(target)) {
            snapTo(x);
            return;
        }
        if (x == target) return;
        target = x;
        travelActive = true;
        lifted = true;
        travelFrom = travelPos;
        travelTarget = x;
        travelSign = Math.signum(travelTarget - travelFrom);
        isFlat = false;
    }

    /** A finger picked the pill up where it stands. */
    void startDrag() {
        dragging = true;
        travelActive = false;
        lifted = true;
        travelSign = 0;
        dragFollow = dragTarget = travelPos;
        travelVel = 0;
        isFlat = false;
    }

    void dragTo(double x) {
        if (dragging) dragTarget = x;
    }

    /** The finger let go, and the pill settles on [x], landing as a tap's does. */
    void release(double x) {
        if (!dragging) return;
        double from = dragFollow;
        dragging = false;
        target = x;
        travelActive = true;
        travelPos = travelFrom = from;
        travelVel = 0;
        travelTarget = x;
        travelSign = Math.signum(travelTarget - travelFrom);
    }

    /** Moves everything on to [nowNanos]. Returns whether anything is still moving. */
    boolean tick(long nowNanos) {
        if (isFlat && !dragging && !travelActive && !lifted) {
            lastFrame = -1;
            return false;
        }
        double dt = lastFrame < 0 ? 0 : Math.min(0.1, (nowNanos - lastFrame) / 1e9);
        lastFrame = nowNanos;
        double now = nowNanos / 1e9;

        boolean travelSettled = true;
        if (travelActive) {
            double[] r = springStep(travelPos, travelVel, travelTarget, dt, TRAVEL_STIFFNESS, TRAVEL_DAMPING);
            travelPos = r[0];
            travelVel = r[1];
            // In pixels: 0.003 of a tab step in BitChord is about a fifth of a dp.
            travelSettled = Math.abs(travelPos - travelTarget) < 0.2 * density && Math.abs(travelVel) < 3 * density;
            if (travelSettled) {
                travelPos = travelTarget;
                travelVel = 0;
            }
        }

        if (dragging) dragFollow += (dragTarget - dragFollow) * (1 - Math.exp(-dt / FOLLOW_TAU));

        if (!dragging && (travelSettled || travelProgress() >= HANDOVER_START)) lifted = false;
        double liftTarget = lifted ? 1.0 : 0.0;
        double[] x = stepLift(liftXPos, liftXVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_X);
        liftXPos = x[0]; liftXVel = x[1];
        double[] y = stepLift(liftYPos, liftYVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_Y);
        liftYPos = y[0]; liftYVel = y[1];
        double[] m = stepLift(liftPos, liftVel, liftTarget, dt, MATERIAL_STIFFNESS, MATERIAL_DAMPING);
        liftPos = m[0]; liftVel = m[1];
        boolean liftSettled = !lifted && liftXPos == 0 && liftYPos == 0 && liftPos == 0;

        if (travelActive && travelSettled && liftSettled && !dragging) travelActive = false;

        double at = dragging ? dragFollow : travelPos;
        if (!squashModel.tracking) squashModel.start();
        squash = squashModel.track(at / density, now, dt);
        if (travelSignEased == 0) {
            travelSignEased = travelSign;
        } else if (travelSignEased != travelSign) {
            travelSignEased += (travelSign - travelSignEased) * (1 - Math.exp(-dt / SIGN_TAU));
            if (Math.abs(travelSign - travelSignEased) < 0.01) travelSignEased = travelSign;
        }
        // The force's size, with its sign from the way the trip goes, so a trip deforms one way all the way.
        double key = travelSignEased;
        if (key != 0) squash = squash * (1 - Math.abs(key)) - key * Math.abs(squash);

        double handoverTarget = lifted ? 0.0 : 1.0;
        double tau = handoverTarget > handover ? HANDOVER_TAU : GLASS_RETURN_TAU;
        handover += (handoverTarget - handover) * (1 - Math.exp(-dt / tau));
        if (Math.abs(handoverTarget - handover) < 0.002) handover = handoverTarget;

        boolean settled = !travelActive && !dragging && liftSettled && Math.abs(squash) < 0.0005 && handover >= 1.0;
        if (settled) {
            squashModel.stop();
            squash = 0;
            travelSign = travelSignEased = 0;
            lastFrame = -1;
        }
        publish();
        isFlat = settled;
        return !settled;
    }

    private void publish() {
        position = (float) (dragging ? dragFollow : travelPos);
        liftX = (float) liftXPos;
        liftY = (float) liftYPos;
        material = (float) Math.max(0, Math.min(1, liftPos));
        deviation = (float) squash;
        glassPresence = (float) Math.max(0, Math.min(1, 1 - handover));
    }

    private double travelProgress() {
        double span = Math.abs(travelTarget - travelFrom);
        if (span < 1e-6) return 1.0;
        return Math.max(0, Math.min(1, 1 - Math.abs(travelTarget - travelPos) / span));
    }

    /** The width the pill is drawn at, between [rest] and [raised], squashed. */
    float liveWidth(float rest, float raised) {
        return (rest + (raised - rest) * liftX) * (1 + deviation);
    }

    /** The height the pill is drawn at, between [rest] and [raised], squashed. */
    float liveHeight(float rest, float raised) {
        return (rest + (raised - rest) * liftY) * (1 - deviation);
    }

    /** Semi-implicit Euler in 1/240 s substeps, so a long frame can't blow it up. */
    static double[] springStep(double x, double vel, double target, double dt, double stiffness, double damping) {
        double t = dt, px = x, pv = vel;
        while (t > 0) {
            double step = Math.min(t, 1 / 240.0);
            double accel = -stiffness * (px - target) - damping * pv;
            pv += accel * step;
            px += pv * step;
            t -= step;
        }
        return new double[]{px, pv};
    }

    /** A spring step snapped to its target once it has nothing left to show. */
    static double[] stepLift(double x, double vel, double target, double dt, double stiffness, double damping) {
        double[] r = springStep(x, vel, target, dt, stiffness, damping);
        if (Math.abs(r[0] - target) < 0.0008 && Math.abs(r[1]) < 0.01) return new double[]{target, 0};
        return r;
    }

    /**
     * Acceleration to deformation: the pill's place over a short window, differentiated twice and averaged, scaled
     * and clamped, then eased so one noisy frame can't flick it. Tuned in dp/s².
     */
    static final class Squash {
        private static final double SAMPLE_WINDOW = 0.3;
        private static final double SENSITIVITY = 0.00007;
        /** ±12 %: the pill travels inside the bar, and more would climb out of it. */
        private static final double MAX_DEFORMATION = 0.12;
        private static final double RESPONSE_TIME = 0.18;

        private final ArrayList<double[]> history = new ArrayList<>();
        boolean tracking;
        private double value;

        void start() {
            history.clear();
            value = 0;
            tracking = true;
        }

        void stop() {
            tracking = false;
            history.clear();
            value = 0;
        }

        double track(double x, double now, double dt) {
            if (!tracking) return value;
            history.add(new double[]{x, now});
            double cutoff = now - SAMPLE_WINDOW;
            while (!history.isEmpty() && history.get(0)[1] < cutoff) history.remove(0);
            double raw = Math.max(-MAX_DEFORMATION, Math.min(MAX_DEFORMATION, averageAcceleration() * SENSITIVITY));
            double ease = Math.max(0, Math.min(1, dt / RESPONSE_TIME));
            value += (raw - value) * ease;
            return value;
        }

        private double averageAcceleration() {
            int n = history.size();
            if (n < 3) return 0;
            double[] vel = new double[n - 1];
            double[] when = new double[n - 1];
            int count = 0;
            for (int i = 1; i < n; i++) {
                double dt = history.get(i)[1] - history.get(i - 1)[1];
                if (dt <= 0) continue;
                vel[count] = (history.get(i)[0] - history.get(i - 1)[0]) / dt;
                when[count] = (history.get(i)[1] + history.get(i - 1)[1]) / 2;
                count++;
            }
            if (count < 2) return 0;
            double total = 0;
            int used = 0;
            for (int i = 1; i < count; i++) {
                double dt = when[i] - when[i - 1];
                if (dt <= 0) continue;
                total += (vel[i] - vel[i - 1]) / dt;
                used++;
            }
            return used == 0 ? 0 : total / used;
        }
    }
}
