package com.android.phasebeam;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class PhaseBeamRenderer implements GLSurfaceView.Renderer
{
    private static final String TAG = "PhaseBeamRenderer";

    // Longest frame step the simulation will take (two steps of the original). Anything longer
    // (screen was off, wallpaper was hidden, the GL thread got stalled) is treated as this long,
    // like the original which simply paused its script while invisible instead of fast-forwarding it.
    private static final float MAX_FRAME_MS = ParticleManager.REFERENCE_FRAME_MS * 2;

    // VBOs (and the int offset variant of glVertexAttribPointer) are only usable from API 9 on
    private static final boolean USE_VBO = Build.VERSION.SDK_INT >= Build.VERSION_CODES.GINGERBREAD;

    // Every particle is drawn as a square of two triangles (see dot_vs) instead of a point sprite.
    // Per vertex: x, y, z of the particle, then the corner of its square (-1 or +1 on both axes).
    private static final int VERTICES_PER_PARTICLE = 6;
    private static final int QUAD_VERTEX_FLOATS = ParticleManager.PROPERTY_COUNT + 2;
    private static final float[] QUAD_CORNERS = { -1, -1,  1, -1,  -1, 1,  -1, 1,  1, -1,  1, 1 };

    // Bytes per particle vertex / background vertex
    private static final int QUAD_STRIDE = QUAD_VERTEX_FLOATS * 4;
    private static final int BACKGROUND_STRIDE = 5 * 4;

    //region Data
        private final Context context;
        private final ParticleManager particleManager = new ParticleManager();
        private int densityDPI;
        private long lastFrameNanos = 0;
        // Set from the UI thread when the wallpaper becomes visible again
        private volatile boolean resetFrameTimer = true;
    //endregion

    //region OpenGL ES2.0 Data
        // Shader program ID
        private int backgroundProgramId;
        private int particleProgramId;

        // Vertex Buffer Object (VBO)
        private int backgroundVboId;
        private int dotVboId;
        private int beamVboId;

        // Client side copies of the vertex data, reused every frame (no per frame allocations)
        private final FloatBuffer backgroundVertexBuffer;
        private final FloatBuffer dotVertexBuffer;
        private final FloatBuffer beamVertexBuffer;
        private final float[] dotQuadData;
        private final float[] beamQuadData;
        private final int quadDataSize;

        // Texture id for particles
        private int dotTextureId;
        private int beamTextureId;

        // Scaling factor
        private float scaleSize;

        // Size of one pixel in clip space
        private float pixelSizeX;
        private float pixelSizeY;

        // Background program locations
        private int aBackgroundPositionLocation;
        private int aBackgroundColorLocation;
        private int uBackgroundXOffsetLocation;

        // Particle program locations
        private int aParticlePositionLocation;
        private int aParticleCornerLocation;
        private int uParticleScaleLocation;
        private int uParticlePixelSizeLocation;
        private int uParticleXOffsetLocation;
        private int uParticleTextureLocation;
    //endregion

    public PhaseBeamRenderer(Context context)
    {
        this.context = context;

        backgroundVertexBuffer = allocateFloatBuffer(BackgroundManager.vertexData.length);
        backgroundVertexBuffer.put(BackgroundManager.vertexData).position(0);

        final int quadFloats = particleManager.getParticleCount() * VERTICES_PER_PARTICLE * QUAD_VERTEX_FLOATS;
        quadDataSize = quadFloats * 4;
        dotQuadData = createQuadData(quadFloats);
        beamQuadData = createQuadData(quadFloats);
        dotVertexBuffer = allocateFloatBuffer(quadFloats);
        beamVertexBuffer = allocateFloatBuffer(quadFloats);
    }

    private static FloatBuffer allocateFloatBuffer(int floatCount)
    {
        return ByteBuffer.allocateDirect(floatCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static float[] createQuadData(int floatCount)
    {
        final float[] quads = new float[floatCount];

        // The corners never change, only the particle positions are copied in every frame
        for (int vertex = 0; vertex * QUAD_VERTEX_FLOATS < floatCount; vertex++)
        {
            final int index = vertex * QUAD_VERTEX_FLOATS + ParticleManager.PROPERTY_COUNT;
            final int corner = (vertex % VERTICES_PER_PARTICLE) * 2;
            quads[index] = QUAD_CORNERS[corner];
            quads[index + 1] = QUAD_CORNERS[corner + 1];
        }

        return quads;
    }

    private static void updateQuadData(float[] particleData, float[] quads)
    {
        int index = 0;

        for (int particle = 0; particle < particleData.length; particle += ParticleManager.PROPERTY_COUNT)
        {
            for (int vertex = 0; vertex < VERTICES_PER_PARTICLE; vertex++, index += QUAD_VERTEX_FLOATS)
            {
                quads[index + ParticleManager.X] = particleData[particle + ParticleManager.X];
                quads[index + ParticleManager.Y] = particleData[particle + ParticleManager.Y];
                quads[index + ParticleManager.Z] = particleData[particle + ParticleManager.Z];
            }
        }
    }

    //region Surface handling
        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config)
        {
            // Set the clear color
            GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f);

            // Enable blending for transparency
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE);

            // Called on first start and every time the EGL context was lost: everything GL side
            // has to be recreated, the particle state itself lives on.
            setupBackground();

            setupParticles();

            resetFrameTimer = true;
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height)
        {
            GLES20.glViewport(0, 0, width, height);
            scaleSize = densityDPI / 240.0f;
            pixelSizeX = 2.0f / Math.max(width, 1);
            pixelSizeY = 2.0f / Math.max(height, 1);
        }

        /** The wallpaper became visible again: continue where we left off instead of catching up. */
        public void onResume()
        {
            resetFrameTimer = true;
        }

        /** The wallpaper got hidden. */
        public void onPause()
        {
        }
    //endregion

    //region Setters
        public void setDensityDPI(int densityDPI)
        {
            this.densityDPI = densityDPI;
        }

        public void setOffset(float xOffset, float yOffset, int xPixels, int yPixels)
        {
            particleManager.setXOffset(xOffset);
        }
    //endregion

    //region Draw handling
        @Override
        public void onDrawFrame(GL10 gl)
        {
            final long now = System.nanoTime();
            float deltaMs;

            if (resetFrameTimer || lastFrameNanos == 0)
            {
                resetFrameTimer = false;
                deltaMs = 0.0f;
                fpsWindowStart = 0; // don't count the paused time in the fps log
                fpsFrames = 0;
            }
            else
            {
                deltaMs = (now - lastFrameNanos) / 1000000.0f;
                if (deltaMs < 0.0f)
                {
                    deltaMs = 0.0f;
                }
                else if (deltaMs > MAX_FRAME_MS)
                {
                    deltaMs = MAX_FRAME_MS;
                }
            }
            lastFrameNanos = now;

            logFps(now);

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            particleManager.tickXOffset();
            drawBackground();

            // Update and draw beams and dots, in the order the original drew them
            particleManager.updateParticles(deltaMs);
            drawParticle(particleManager.getBeamData(), beamQuadData, beamVertexBuffer, beamVboId, beamTextureId);
            drawParticle(particleManager.getParticleData(), dotQuadData, dotVertexBuffer, dotVboId, dotTextureId);
        }
    //endregion

    //region Debug
        // Frame rate log, off by default. Enable with: adb shell setprop log.tag.PhaseBeamFps DEBUG
        private static final String FPS_TAG = "PhaseBeamFps";
        private long fpsWindowStart = 0;
        private int fpsFrames = 0;

        private void logFps(long now)
        {
            fpsFrames++;
            if (fpsWindowStart == 0)
            {
                fpsWindowStart = now;
            }
            else if (now - fpsWindowStart >= 5000000000L)
            {
                if (Log.isLoggable(FPS_TAG, Log.DEBUG))
                {
                    Log.d(FPS_TAG, "fps: " + (fpsFrames * 1000000000.0f / (now - fpsWindowStart)));
                }
                fpsWindowStart = now;
                fpsFrames = 0;
            }
        }
    //endregion

    //region Drawing functions
        private void setupBackground()
        {
            backgroundProgramId = setupProgram(R.raw.bg_vs, R.raw.bg_fs);

            // Fetch shader locations as Mali/Adreno sort these differently
            aBackgroundPositionLocation = GLES20.glGetAttribLocation(backgroundProgramId, "aPosition");
            aBackgroundColorLocation = GLES20.glGetAttribLocation(backgroundProgramId, "aColor");
            uBackgroundXOffsetLocation = GLES20.glGetUniformLocation(backgroundProgramId, "uXOffset");

            Log.d(TAG, "background position location: " + aBackgroundPositionLocation);
            Log.d(TAG, "background color location: " + aBackgroundColorLocation);
            Log.d(TAG, "background offset location: " + uBackgroundXOffsetLocation);

            if (USE_VBO)
            {
                int[] buffers = new int[1];
                GLES20.glGenBuffers(1, buffers, 0);
                backgroundVboId = buffers[0];

                // Upload once, the background never changes
                backgroundVertexBuffer.position(0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, backgroundVboId);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, BackgroundManager.vertexDataSize,
                        backgroundVertexBuffer, GLES20.GL_STATIC_DRAW);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            }
        }

        private void setupParticles()
        {
            particleProgramId = setupProgram(R.raw.dot_vs, R.raw.dot_fs);

            // Fetch shader locations as Mali/Adreno sort these differently
            aParticlePositionLocation = GLES20.glGetAttribLocation(particleProgramId, "aPosition");
            aParticleCornerLocation = GLES20.glGetAttribLocation(particleProgramId, "aCorner");
            uParticleScaleLocation = GLES20.glGetUniformLocation(particleProgramId, "uScaleSize");
            uParticlePixelSizeLocation = GLES20.glGetUniformLocation(particleProgramId, "uPixelSize");
            uParticleXOffsetLocation = GLES20.glGetUniformLocation(particleProgramId, "uXOffset");
            uParticleTextureLocation = GLES20.glGetUniformLocation(particleProgramId, "uTexture");

            Log.d(TAG, "particle position location: " + aParticlePositionLocation);
            Log.d(TAG, "particle corner location: " + aParticleCornerLocation);
            Log.d(TAG, "particle scale location: " + uParticleScaleLocation);
            Log.d(TAG, "particle pixel size location: " + uParticlePixelSizeLocation);
            Log.d(TAG, "particle offset location: " + uParticleXOffsetLocation);
            Log.d(TAG, "particle texture location: " + uParticleTextureLocation);

            // Load particle texture
            dotTextureId = loadTexture(R.drawable.dot);
            beamTextureId = loadTexture(R.drawable.beam);

            if (USE_VBO)
            {
                int[] buffers = new int[2];
                GLES20.glGenBuffers(2, buffers, 0);
                dotVboId = buffers[0];
                beamVboId = buffers[1];

                // Allocate storage once, it is refilled with glBufferSubData every frame
                updateQuadData(particleManager.getParticleData(), dotQuadData);
                dotVertexBuffer.position(0);
                dotVertexBuffer.put(dotQuadData).position(0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, dotVboId);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quadDataSize,
                        dotVertexBuffer, GLES20.GL_DYNAMIC_DRAW);

                updateQuadData(particleManager.getBeamData(), beamQuadData);
                beamVertexBuffer.position(0);
                beamVertexBuffer.put(beamQuadData).position(0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, beamVboId);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quadDataSize,
                        beamVertexBuffer, GLES20.GL_DYNAMIC_DRAW);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            }
        }

        private void drawBackground()
        {
            GLES20.glUseProgram(backgroundProgramId);

            if (USE_VBO)
            {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, backgroundVboId);

                // position x, y
                GLES20.glVertexAttribPointer(aBackgroundPositionLocation, 2, GLES20.GL_FLOAT, false, BACKGROUND_STRIDE, 0);

                // color r, g, b
                GLES20.glVertexAttribPointer(aBackgroundColorLocation, 3, GLES20.GL_FLOAT, false, BACKGROUND_STRIDE, 8);
            }
            else
            {
                // position x, y
                backgroundVertexBuffer.position(0);
                GLES20.glVertexAttribPointer(aBackgroundPositionLocation, 2, GLES20.GL_FLOAT, false, BACKGROUND_STRIDE, backgroundVertexBuffer);

                // color r, g, b
                backgroundVertexBuffer.position(2);
                GLES20.glVertexAttribPointer(aBackgroundColorLocation, 3, GLES20.GL_FLOAT, false, BACKGROUND_STRIDE, backgroundVertexBuffer);
                backgroundVertexBuffer.position(0);
            }

            GLES20.glEnableVertexAttribArray(aBackgroundPositionLocation);
            GLES20.glEnableVertexAttribArray(aBackgroundColorLocation);

            // xOffset
            GLES20.glUniform1f(uBackgroundXOffsetLocation, particleManager.backgroundXOffset);

            // Draw the vertices
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, BackgroundManager.vertexCount);

            // Vertex attribute arrays are global state, not per program: don't leave them enabled
            // for the particle program (they would point at the wrong data there)
            GLES20.glDisableVertexAttribArray(aBackgroundPositionLocation);
            GLES20.glDisableVertexAttribArray(aBackgroundColorLocation);
        }

        private void drawParticle(float[] particleData, float[] quadData, FloatBuffer vertexBuffer, int vboId, int textureId)
        {
            // Render particles
            GLES20.glUseProgram(particleProgramId);

            updateQuadData(particleData, quadData);
            vertexBuffer.position(0);
            vertexBuffer.put(quadData).position(0);

            if (USE_VBO)
            {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vboId);
                GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, quadDataSize, vertexBuffer);

                // Pass float x, y and z
                GLES20.glVertexAttribPointer(aParticlePositionLocation, 3, GLES20.GL_FLOAT, false, QUAD_STRIDE, 0);

                // Corner x, y
                GLES20.glVertexAttribPointer(aParticleCornerLocation, 2, GLES20.GL_FLOAT, false, QUAD_STRIDE, ParticleManager.PROPERTY_COUNT * 4);
            }
            else
            {
                // Pass float x, y and z
                vertexBuffer.position(0);
                GLES20.glVertexAttribPointer(aParticlePositionLocation, 3, GLES20.GL_FLOAT, false, QUAD_STRIDE, vertexBuffer);

                // Corner x, y
                vertexBuffer.position(ParticleManager.PROPERTY_COUNT);
                GLES20.glVertexAttribPointer(aParticleCornerLocation, 2, GLES20.GL_FLOAT, false, QUAD_STRIDE, vertexBuffer);
                vertexBuffer.position(0);
            }

            GLES20.glEnableVertexAttribArray(aParticlePositionLocation);
            GLES20.glEnableVertexAttribArray(aParticleCornerLocation);

            // Pass scale size
            GLES20.glUniform1f(uParticleScaleLocation, scaleSize);

            // Pass pixel size
            GLES20.glUniform2f(uParticlePixelSizeLocation, pixelSizeX, pixelSizeY);

            // Pass x offset
            GLES20.glUniform1f(uParticleXOffsetLocation, particleManager.particleXOffset);

            // Bind particle texture
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glUniform1i(uParticleTextureLocation, 0);

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, particleManager.getParticleCount() * VERTICES_PER_PARTICLE);

            GLES20.glDisableVertexAttribArray(aParticlePositionLocation);
            GLES20.glDisableVertexAttribArray(aParticleCornerLocation);

            if (USE_VBO)
            {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            }
        }
    //endregion

    //region OpenGL helper functions
        private int setupProgram(int vertexShaderResourceId, int fragmentShaderResourceId)
        {
            String vertexShaderSource = loadShaderSource(context.getResources(), vertexShaderResourceId);
            String fragmentShaderSource = loadShaderSource(context.getResources(), fragmentShaderResourceId);

            int vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexShaderSource);
            int fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderSource);

            int program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertexShader);
            GLES20.glAttachShader(program, fragmentShader);
            GLES20.glLinkProgram(program);

            // The program keeps them alive, flag them for deletion together with it
            GLES20.glDeleteShader(vertexShader);
            GLES20.glDeleteShader(fragmentShader);

            int[] linkStatus = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0);
            if (linkStatus[0] == 0)
            {
                String error = GLES20.glGetProgramInfoLog(program);
                GLES20.glDeleteProgram(program);
                throw new RuntimeException("Program linking failed: " + error);
            }

            return program;
        }

        private int compileShader(int type, String source)
        {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);

            int[] compiled = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
            if (compiled[0] == 0)
            {
                String error = GLES20.glGetShaderInfoLog(shader);
                GLES20.glDeleteShader(shader);
                throw new RuntimeException("Shader compilation failed: " + error);
            }

            return shader;
        }

        private String loadShaderSource(Resources resources, int resourceId)
        {
            InputStream inputStream = resources.openRawResource(resourceId);
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream));
            StringBuilder shaderSource = new StringBuilder();

            try
            {
                String line;
                while ((line = reader.readLine()) != null)
                {
                    shaderSource.append(line).append("\n");
                }
            }
            catch (IOException e)
            {
                throw new RuntimeException("Failed to read shader source: " + e.getMessage());
            }
            finally
            {
                try
                {
                    inputStream.close();
                }
                catch (IOException ignored) {}
            }

            return shaderSource.toString();
        }

        private int loadTexture(int resourceId)
        {
            // Generate a texture ID
            final int[] textureHandle = new int[1];
            GLES20.glGenTextures(1, textureHandle, 0);

            if (textureHandle[0] != 0)
            {
                // Load the texture resource as a Bitmap
                final BitmapFactory.Options options = new BitmapFactory.Options();
                options.inScaled = false; // No pre-scaling
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                final Bitmap bitmap = BitmapFactory.decodeResource(context.getResources(), resourceId, options);

                // Bind to the texture ID
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureHandle[0]);

                // Set texture parameters
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

                // Load the bitmap into the bound texture
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);

                // Recycle the bitmap, as it's no longer needed
                bitmap.recycle();
            }
            else
            {
                throw new RuntimeException("Error generating texture handle.");
            }

            return textureHandle[0];
        }

    //endregion
}
