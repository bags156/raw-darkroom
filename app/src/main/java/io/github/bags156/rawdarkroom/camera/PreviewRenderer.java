package io.github.bags156.rawdarkroom.camera;

import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.os.SystemClock;
import android.util.Log;

import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.photo.Glimpse;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Draws the camera preview with Natural Colour applied live: camera frames arrive as an external
 * texture, and a fragment shader looks each pixel up in the look's table, uploaded as a 3D
 * texture. Runs on the GLSurfaceView's own thread.
 */
public final class PreviewRenderer implements GLSurfaceView.Renderer {

    private static final String TAG = "PreviewRenderer";

    /** Called on the GL thread when a new surface for camera frames exists. */
    public interface Listener {
        void onSurfaceTextureReady(SurfaceTexture texture);
    }

    private static final String VERTEX =
            "#version 300 es\n"
            + "in vec4 aPosition;\n"
            + "in vec4 aTexCoord;\n"
            + "uniform mat4 uTexMatrix;\n"
            + "out vec2 vTex;\n"
            + "void main() {\n"
            + "  gl_Position = aPosition;\n"
            + "  vTex = (uTexMatrix * aTexCoord).xy;\n"
            + "}\n";

    private static final String FRAGMENT =
            "#version 300 es\n"
            + "#extension GL_OES_EGL_image_external_essl3 : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES uCamera;\n"
            + "uniform mediump sampler3D uLut;\n"
            + "uniform float uMix;\n"
            + "uniform float uLutScale;\n"
            + "uniform float uLutOffset;\n"
            + "in vec2 vTex;\n"
            + "out vec4 fragColor;\n"
            + "void main() {\n"
            + "  vec3 c = clamp(texture(uCamera, vTex).rgb, 0.0, 1.0);\n"
            + "  vec3 g = texture(uLut, c * uLutScale + uLutOffset).rgb;\n"
            + "  fragColor = vec4(mix(c, g, uMix), 1.0);\n"
            + "}\n";

    /** Used if the device cannot compile the 3D-texture shader: the plain camera image. */
    private static final String VERTEX_FALLBACK =
            "attribute vec4 aPosition;\n"
            + "attribute vec4 aTexCoord;\n"
            + "uniform mat4 uTexMatrix;\n"
            + "varying vec2 vTex;\n"
            + "void main() {\n"
            + "  gl_Position = aPosition;\n"
            + "  vTex = (uTexMatrix * aTexCoord).xy;\n"
            + "}\n";

    private static final String FRAGMENT_FALLBACK =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES uCamera;\n"
            + "varying vec2 vTex;\n"
            + "void main() {\n"
            + "  gl_FragColor = texture2D(uCamera, vTex);\n"
            + "}\n";

    private static final float[] QUAD = {
        // x, y, u, v
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f,
    };

    private final GLSurfaceView view;
    private final Listener listener;
    private final FloatBuffer quad;
    private final float[] texMatrix = new float[16];

    private SurfaceTexture surfaceTexture;
    private int cameraTexture;
    private int lutTexture;
    private int program;
    private boolean lutCapable;
    private int aPosition;
    private int aTexCoord;
    private int uTexMatrix;
    private int uCamera;
    private int uLut;
    private int uMix;
    private int uLutScale;
    private int uLutOffset;

    /** The table waiting to be uploaded (set from any thread, used on the GL thread). */
    private volatile Lut3D pendingLut;
    /** The current table, uploaded again if the GL context is recreated. */
    private volatile Lut3D currentLut;
    private int lutSize;
    private volatile float mix = 1f;

    private static final int GLIMPSE_W = 96;
    private static final int GLIMPSE_H = 128;
    private int viewWidth;
    private int viewHeight;
    private int smallFrame;
    private final ByteBuffer smallPixels = ByteBuffer.allocateDirect(4 * GLIMPSE_W * GLIMPSE_H);
    private volatile Glimpse glimpse;
    private volatile long glimpseTime;

    public PreviewRenderer(GLSurfaceView view, Listener listener) {
        this.view = view;
        this.listener = listener;
        quad = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        quad.put(QUAD).position(0);
    }

    /** Sets the look's table. Safe from any thread. */
    public void setLut(Lut3D lut) {
        currentLut = lut;
        pendingLut = lut;
        view.requestRender();
    }

    /** 1 shows the look, 0 the plain camera image. Safe from any thread. */
    public void setMix(float mix) {
        this.mix = mix;
        view.requestRender();
    }

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        int[] tex = new int[2];
        GLES30.glGenTextures(2, tex, 0);
        cameraTexture = tex[0];
        lutTexture = tex[1];

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);

        program = link(VERTEX, FRAGMENT);
        lutCapable = program != 0;
        if (!lutCapable) {
            Log.w(TAG, "3D texture shader unavailable; showing the plain preview");
            program = link(VERTEX_FALLBACK, FRAGMENT_FALLBACK);
        }
        aPosition = GLES30.glGetAttribLocation(program, "aPosition");
        aTexCoord = GLES30.glGetAttribLocation(program, "aTexCoord");
        uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix");
        uCamera = GLES30.glGetUniformLocation(program, "uCamera");
        if (lutCapable) {
            uLut = GLES30.glGetUniformLocation(program, "uLut");
            uMix = GLES30.glGetUniformLocation(program, "uMix");
            uLutScale = GLES30.glGetUniformLocation(program, "uLutScale");
            uLutOffset = GLES30.glGetUniformLocation(program, "uLutOffset");
        }
        lutSize = 0;
        pendingLut = currentLut;
        prepareGlimpse();

        if (surfaceTexture != null) {
            surfaceTexture.release();
        }
        surfaceTexture = new SurfaceTexture(cameraTexture);
        surfaceTexture.setOnFrameAvailableListener(st -> view.requestRender());
        listener.onSurfaceTextureReady(surfaceTexture);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        viewWidth = width;
        viewHeight = height;
        GLES30.glViewport(0, 0, width, height);
    }

    /** What the viewfinder shows right now, tiny and without the look; null if unknown. */
    public Glimpse glimpse() {
        return SystemClock.uptimeMillis() - glimpseTime < 1500 ? glimpse : null;
    }

    /** Draws the camera frame once more, very small, and keeps a copy of the pixels. */
    private void takeGlimpse() {
        long now = SystemClock.uptimeMillis();
        if (now - glimpseTime < 300 || smallFrame == 0) {
            return;
        }
        for (int i = 0; i < 8 && GLES30.glGetError() != GLES30.GL_NO_ERROR; i++) {
            Log.w(TAG, "earlier GL error"); // Not ours.
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, smallFrame);
        GLES30.glViewport(0, 0, GLIMPSE_W, GLIMPSE_H);
        if (lutCapable) {
            GLES30.glUniform1f(uMix, 0f);
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        smallPixels.position(0);
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1);
        GLES30.glReadPixels(0, 0, GLIMPSE_W, GLIMPSE_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
                smallPixels);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, viewWidth, viewHeight);
        if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            smallFrame = 0; // Not on this phone, then.
            return;
        }
        int[] argb = new int[GLIMPSE_W * GLIMPSE_H];
        for (int i = 0; i < argb.length; i++) {
            argb[i] = 0xFF000000 | (smallPixels.get(4 * i) & 0xFF) << 16
                    | (smallPixels.get(4 * i + 1) & 0xFF) << 8 | (smallPixels.get(4 * i + 2) & 0xFF);
        }
        glimpse = new Glimpse(GLIMPSE_W, GLIMPSE_H, argb);
        glimpseTime = now;
    }

    private void prepareGlimpse() {
        int[] id = new int[2];
        GLES30.glGenTextures(1, id, 0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0]);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, GLIMPSE_W, GLIMPSE_H, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
        GLES30.glGenFramebuffers(1, id, 1);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[1]);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, id[0], 0);
        boolean ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
                == GLES30.GL_FRAMEBUFFER_COMPLETE;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        smallFrame = ok ? id[1] : 0;
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        SurfaceTexture st = surfaceTexture;
        if (st == null) {
            return;
        }
        try {
            st.updateTexImage();
        } catch (RuntimeException e) {
            // The surface was abandoned (camera closing); nothing to draw.
            return;
        }
        st.getTransformMatrix(texMatrix);

        Lut3D lut = pendingLut;
        if (lut != null && lutCapable) {
            pendingLut = null;
            upload(lut);
        }

        GLES30.glClearColor(0f, 0f, 0f, 1f);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        GLES30.glUseProgram(program);

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture);
        GLES30.glUniform1i(uCamera, 0);
        if (lutCapable) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture);
            GLES30.glUniform1i(uLut, 1);
            GLES30.glUniform1f(uMix, lutSize > 0 ? mix : 0f);
            float n = Math.max(2, lutSize);
            // Map 0..1 onto the centres of the first and last texels.
            GLES30.glUniform1f(uLutScale, (n - 1f) / n);
            GLES30.glUniform1f(uLutOffset, 0.5f / n);
        }
        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);

        quad.position(0);
        GLES30.glVertexAttribPointer(aPosition, 2, GLES30.GL_FLOAT, false, 16, quad);
        GLES30.glEnableVertexAttribArray(aPosition);
        quad.position(2);
        GLES30.glVertexAttribPointer(aTexCoord, 2, GLES30.GL_FLOAT, false, 16, quad);
        GLES30.glEnableVertexAttribArray(aTexCoord);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        takeGlimpse();
        GLES30.glDisableVertexAttribArray(aPosition);
        GLES30.glDisableVertexAttribArray(aTexCoord);
    }

    private void upload(Lut3D lut) {
        int n = lut.size;
        ByteBuffer bytes = ByteBuffer.allocateDirect(n * n * n * 3).order(ByteOrder.nativeOrder());
        bytes.put(lut.toRgb8()).position(0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8, n, n, n, 0,
                GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, bytes);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE);
        lutSize = n;
    }

    /** Releases the camera surface. Call on the GL thread (queueEvent) or after it has stopped. */
    public void release() {
        if (surfaceTexture != null) {
            surfaceTexture.release();
            surfaceTexture = null;
        }
    }

    private static int link(String vertexSource, String fragmentSource) {
        int vs = compile(GLES30.GL_VERTEX_SHADER, vertexSource);
        int fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource);
        if (vs == 0 || fs == 0) {
            return 0;
        }
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, vs);
        GLES30.glAttachShader(p, fs);
        GLES30.glLinkProgram(p);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "link failed: " + GLES30.glGetProgramInfoLog(p));
            GLES30.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int compile(int type, String source) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, source);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "compile failed: " + GLES30.glGetShaderInfoLog(s));
            GLES30.glDeleteShader(s);
            return 0;
        }
        return s;
    }
}
