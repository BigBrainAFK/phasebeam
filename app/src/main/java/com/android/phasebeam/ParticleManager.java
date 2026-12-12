package com.android.phasebeam;

import java.util.Random;

public class ParticleManager
{
    // Per particle data, also the vertex layout: x, y, z
    static final int X = 0;
    static final int Y = 1;
    static final int Z = 2;
    static final int PROPERTY_COUNT = 3;

    // Length of one simulation step of the original. Its root() returned 66, which RenderScript
    // (JB to M, rsContext.cpp) turned into a vsync divider: (66 + 15) / 16 = every 5th vsync,
    // so 5 * 16.67 ms = 83.3 ms per step (12 steps per second) on the 60 Hz phones of the time.
    static final float REFERENCE_FRAME_MS = 5 * 1000.0f / 60.0f;

    private final Random random = new Random();

    //region Particle data
        // DOT_COUNT of the original, for the dots and the beams
        private final int particleCount = 28;
        private final int particleArrayLength = particleCount * PROPERTY_COUNT;
        private final int particleArrayDataSize = particleArrayLength * 4;
        private final float[] particleData = new float[particleArrayLength];
        private final float[] beamData = new float[particleArrayLength];
    //endregion

    //region Dimensional data
        // Set from the UI thread. The old/new values are per wallpaper instance: as statics the
        // preview and the real wallpaper would toggle each other's "is scrolling" state.
        // Starts at the fixed value the original always drew with
        public volatile float xOffset = 0.5f;
        private float oldXOffset = 0.5f;
        private float newXOffset = 0.5f;
        public float backgroundXOffset = 0.0f;
        public float particleXOffset = 0.0f;
    //endregion

    ParticleManager()
    {
        initializeParticles();
    }

    public int getParticleArrayDataSize()
    {
        return this.particleArrayDataSize;
    }

    public float[] getParticleData()
    {
        return particleData;
    }

    public float[] getBeamData()
    {
        return beamData;
    }

    public int getParticleCount()
    {
        return particleCount;
    }

    public void setXOffset(float launcherXOffset)
    {
        // Parallax was planned in the original but never enabled, it always drew with xOffset 0.5
        // and the dot placement is made for that. Modern launchers report 0 on the first page:
        // there it keeps the original's look, pages to the right move the dots further left
        // (bigger ones more) and the background a bit.
        this.xOffset = 0.5f + launcherXOffset * 0.5f;
    }

    private void initializeParticles()
    {
        final float[] p = particleData;

        for (int i = 0; i < particleCount; i++)
        {
            final int index = i * PROPERTY_COUNT;

            // Dots start right of the screen center, the xOffset shift of the shader moves them left
            // (more the bigger they are)
            p[index + X] = boundRandom(0.0f, 3.0f);
            p[index + Y] = boundRandom(-1.25f, 1.25f);

            float z;

            // Same order as the original: its "else if (i < 4)" random 10 .. 20 branch came after
            // "i < 7" and never ran, so dots 3 .. 6 are all 25
            if (i < 3)
            {
                z = 14.0f;
            }
            else if (i < 7)
            {
                z = 25.0f;
            }
            else if (i == 10)
            {
                z = 24.0f;
                p[index + X] = 1.0f;
            }
            else
            {
                z = boundRandom(6.0f, 14.0f);
            }

            p[index + Z] = z;
        }

        final float[] b = beamData;

        for (int i = 0; i < particleCount; i++)
        {
            final int index = i * PROPERTY_COUNT;

            float z;

            if (i < 20)
            {
                z = boundRandom(4.0f, 10.0f) / 2.0f;
            }
            else
            {
                z = boundRandom(4.0f, 35.0f) / 2.0f;
            }

            b[index + X] = boundRandom(-1.25f, 1.25f);
            b[index + Y] = boundRandom(-1.05f, 1.205f);
            b[index + Z] = z;
        }
    }

    public void updateParticles(float deltaMs)
    {
        final float[] p = particleData;
        final float[] b = beamData;
        final float deltaTimeFactor = deltaMs / REFERENCE_FRAME_MS; // 1.0 == one step of the original script
        // Like the original's planned code, particles only rise while the offset stands still
        final boolean moving = newXOffset == oldXOffset;

        for (int i = 0; i < particleCount; i++)
        {
            final int index = i * PROPERTY_COUNT;

            if (moving)
            {
                if (b[index + X] / b[index + Z] > 0.5f)
                {
                    b[index + X] = -1.0f;
                }

                if (p[index + X] / p[index + Z] > 0.5f)
                {
                    p[index + X] = -1.0f;
                }

                if (b[index + Y] > 1.05f)
                {
                    b[index + Y] = -1.05f;
                    b[index + X] = boundRandom(-1.25f, 1.25f);
                }
                else
                {
                    b[index + Y] += 0.000160f * deltaTimeFactor * b[index + Z];
                }

                if (p[index + Y] > 1.25f)
                {
                    p[index + Y] = -1.25f;
                    p[index + X] = boundRandom(0.0f, 3.0f);
                }
                else
                {
                    p[index + Y] += 0.00022f * deltaTimeFactor * p[index + Z];
                }
            }

            b[index + X] += 0.0001f * deltaTimeFactor * b[index + Z];

            // The original moved its beam pointer on before this line, so a dot drifts with the z of
            // the next beam. The last dot read past the end of the beams there, here it wraps around.
            final int nextBeam = (i < particleCount - 1) ? index + PROPERTY_COUNT : 0;
            p[index + X] += 0.0001560f * deltaTimeFactor * b[nextBeam + Z];
        }

        particleXOffset = newXOffset;
    }

    public void tickXOffset()
    {
        oldXOffset = newXOffset;
        newXOffset = xOffset * 2;

        if (newXOffset != oldXOffset)
        {
            backgroundXOffset = -xOffset / 2.0f;
        }
    }

    private float boundRandom(float min, float max)
    {
        return min + random.nextFloat() * (max - min);
    }
}
