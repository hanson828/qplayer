package dev.t1m3.qplayer.lyric;

/**
 * Damped harmonic spring with unit mass, advanced by its exact closed-form
 * solution instead of numeric integration. A step of {@code 2 dt} lands exactly
 * where two steps of {@code dt} do, so the motion is the same at any frame rate,
 * and velocity carries over when the target moves mid-flight.
 */
public final class LyricSpring {

    private static final float SETTLE_DISTANCE = 0.05f;
    private static final float SETTLE_VELOCITY = 0.5f;

    private final double omega;
    private final double omegaSq;
    private final double zeta;
    private final double zetaOmega;
    private final double damped;
    private final double r1;
    private final double r2;
    private final double invR1MinusR2;

    public LyricSpring(double stiffness, double damping) {
        omega = Math.sqrt(stiffness);
        omegaSq = omega * omega;
        zeta = damping / (2.0 * omega);
        zetaOmega = zeta * omega;
        if (zeta < 1.0) {
            damped = omega * Math.sqrt(1.0 - zeta * zeta);
            r1 = 0.0;
            r2 = 0.0;
            invR1MinusR2 = 0.0;
        } else if (zeta > 1.0) {
            double root = Math.sqrt(zeta * zeta - 1.0);
            damped = 0.0;
            r1 = -omega * (zeta - root);
            r2 = -omega * (zeta + root);
            invR1MinusR2 = 1.0 / (r1 - r2);
        } else {
            damped = 0.0;
            r1 = 0.0;
            r2 = 0.0;
            invR1MinusR2 = 0.0;
        }
    }

    public static LyricSpring critical(double stiffness) {
        return new LyricSpring(stiffness, 2.0 * Math.sqrt(stiffness));
    }

    /**
     * Precompute the exact 2x2 state transition matrix {@code [m00, m01, m10, m11]}
     * for advancing any number of oscillators by the same {@code dt} seconds.
     */
    public void prepareStep(double dt, double[] out4) {
        if (dt <= 0.0) {
            out4[0] = 1.0;
            out4[1] = 0.0;
            out4[2] = 0.0;
            out4[3] = 1.0;
            return;
        }
        if (zeta < 1.0) {
            double decay = Math.exp(-zetaOmega * dt);
            double cos = Math.cos(damped * dt);
            double sinOverDamped = Math.sin(damped * dt) / damped;
            out4[0] = decay * (cos + zetaOmega * sinOverDamped);
            out4[1] = decay * sinOverDamped;
            out4[2] = decay * (-omegaSq * sinOverDamped);
            out4[3] = decay * (cos - zetaOmega * sinOverDamped);
        } else if (zeta == 1.0) {
            double decay = Math.exp(-omega * dt);
            double omegaDt = omega * dt;
            out4[0] = (1.0 + omegaDt) * decay;
            out4[1] = dt * decay;
            out4[2] = (-omegaSq * dt) * decay;
            out4[3] = (1.0 - omegaDt) * decay;
        } else {
            double e1 = Math.exp(r1 * dt);
            double e2 = Math.exp(r2 * dt);
            out4[0] = (r1 * e2 - r2 * e1) * invR1MinusR2;
            out4[1] = (e1 - e2) * invR1MinusR2;
            out4[2] = (r1 * r2 * (e2 - e1)) * invR1MinusR2;
            out4[3] = (r1 * e1 - r2 * e2) * invR1MinusR2;
        }
    }

    /** Advance one oscillator using coefficients from {@link #prepareStep(double, double[])}. */
    public void stepPrepared(float[] position, float[] velocity, int i, float target, double[] coeffs) {
        double x = position[i] - target;
        double v = velocity[i];
        if (x == 0.0 && v == 0.0) {
            position[i] = target;
            velocity[i] = 0f;
            return;
        }
        double nextX = coeffs[0] * x + coeffs[1] * v;
        double nextV = coeffs[2] * x + coeffs[3] * v;
        if (Math.abs(nextX) < SETTLE_DISTANCE && Math.abs(nextV) < SETTLE_VELOCITY) {
            nextX = 0.0;
            nextV = 0.0;
        }
        position[i] = (float) (target + nextX);
        velocity[i] = (float) nextV;
    }

    /** Advance {@code position[i]} / {@code velocity[i]} toward {@code target} by {@code dt} seconds. */
    public void step(float[] position, float[] velocity, int i, float target, double dt) {
        double x = position[i] - target;
        double v = velocity[i];
        if (x == 0.0 && v == 0.0) {
            position[i] = target;
            velocity[i] = 0f;
            return;
        }
        if (dt > 0.0) {
            double nextX;
            double nextV;
            if (zeta < 1.0) {
                double decay = Math.exp(-zetaOmega * dt);
                double cos = Math.cos(damped * dt);
                double sin = Math.sin(damped * dt);
                nextX = decay * (x * cos + (v + zetaOmega * x) / damped * sin);
                nextV = decay * (v * cos - (zetaOmega * v + omegaSq * x) / damped * sin);
            } else if (zeta == 1.0) {
                double decay = Math.exp(-omega * dt);
                double c = v + omega * x;
                nextX = (x + c * dt) * decay;
                nextV = (v - omega * c * dt) * decay;
            } else {
                double a = (v - r2 * x) * invR1MinusR2;
                double b = x - a;
                double e1 = Math.exp(r1 * dt);
                double e2 = Math.exp(r2 * dt);
                nextX = a * e1 + b * e2;
                nextV = a * r1 * e1 + b * r2 * e2;
            }
            x = nextX;
            v = nextV;
        }
        if (Math.abs(x) < SETTLE_DISTANCE && Math.abs(v) < SETTLE_VELOCITY) {
            x = 0.0;
            v = 0.0;
        }
        position[i] = (float) (target + x);
        velocity[i] = (float) v;
    }
}
