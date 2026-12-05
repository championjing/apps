package com.champ.usbwebcam;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 竖屏推流的 GL 旋转管道。
 *
 * Camera2 在绝大多数机型上只提供横屏输出尺寸（例如 1920×1080），没有 9:16 的
 * 1080×1920，所以不能直接把竖屏尺寸的 Surface 交给相机会话。这里让相机输出到
 * 横屏尺寸的 SurfaceTexture，再用 OpenGL 把画面旋转 90°/270° 后绘制到竖屏尺寸的
 * 编码器输入 Surface（以及预览 SurfaceView），从而编码出真正的竖屏 H.264。
 */
class GlStreamer implements SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "GlStreamer";
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static float[] buildQuad(float sx, float sy) {
        return new float[]{
                -sx, -sy,
                 sx, -sy,
                -sx,  sy,
                 sx,  sy,
        };
    }
    private static final float[] TEX = {
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
    };

    private static final String VERTEX_SHADER =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "    gl_Position = aPos;\n" +
            "    vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "}\n";

    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "void main() {\n" +
            "    gl_FragColor = texture2D(sTex, vTex);\n" +
            "}\n";

    private final int captureW;
    private final int captureH;
    private final int outW;
    private final int outH;
    private final float rotationDegrees;
    private final boolean cropToFill;

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface encoderEglSurface = EGL14.EGL_NO_SURFACE;
    private EGLSurface previewEglSurface = EGL14.EGL_NO_SURFACE;
    private EGLConfig eglConfig;

    private int program;
    private int aPosLoc;
    private int aTexLoc;
    private int uTexMatrixLoc;
    private int uTexLoc;

    private int oesTexture;
    private SurfaceTexture cameraTexture;
    private Surface cameraSurface;

    private final FloatBuffer quadBuffer;
    private final FloatBuffer texBuffer;
    private final float[] stMatrix = new float[16];
    private final float[] rotMatrix = new float[16];
    private final float[] finalMatrix = new float[16];


    GlStreamer(int captureW, int captureH, int outW, int outH,
               float rotationDegrees, boolean cropToFill,
               Surface encoderSurface, Handler handler) throws Exception {
        this.captureW = captureW;
        this.captureH = captureH;
        this.outW = outW;
        this.outH = outH;
        this.rotationDegrees = rotationDegrees;
        this.cropToFill = cropToFill;

        quadBuffer = toBuffer(cropToFill
                ? buildQuad(1f, 1f)
                : buildQuad(
                        quadScaleX(rotationDegrees, captureW, captureH, outW, outH),
                        quadScaleY(rotationDegrees, captureW, captureH, outW, outH)));
        texBuffer = toBuffer(TEX);

        initEgl(encoderSurface);
        initProgram();
        initTexture(handler);
        buildRotationMatrix();
    }

    Surface getCameraSurface() {
        return cameraSurface;
    }

    /** 预览 SurfaceView 可用后调用，让同一帧同时画到预览窗口。 */
    void setPreviewSurface(Surface surface) {
        if (surface == null || !surface.isValid()) return;
        releasePreviewSurface();
        int[] attribs = {EGL14.EGL_NONE};
        previewEglSurface = EGL14.eglCreateWindowSurface(
                display, eglConfig, surface, attribs, 0);
        if (previewEglSurface == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "create preview egl surface failed: 0x"
                    + Integer.toHexString(EGL14.eglGetError()));
        }
    }

    private void releasePreviewSurface() {
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context);
            EGL14.eglDestroySurface(display, previewEglSurface);
            previewEglSurface = EGL14.EGL_NO_SURFACE;
        }
    }

    private void initEgl(Surface encoderSurface) throws Exception {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) throw new Exception("eglGetDisplay 失败");

        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw new Exception("eglInitialize 失败");
        }

        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0)
                || num[0] == 0) {
            throw new Exception("eglChooseConfig 失败");
        }
        eglConfig = configs[0];

        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT,
                ctxAttribs, 0);
        if (context == EGL14.EGL_NO_CONTEXT) throw new Exception("eglCreateContext 失败");

        int[] surfAttribs = {EGL14.EGL_NONE};
        encoderEglSurface = EGL14.eglCreateWindowSurface(
                display, eglConfig, encoderSurface, surfAttribs, 0);
        if (encoderEglSurface == EGL14.EGL_NO_SURFACE) {
            throw new Exception("编码器 EGLSurface 创建失败");
        }
        makeCurrent(encoderEglSurface);
    }

    private void makeCurrent(EGLSurface surface) throws Exception {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
            throw new Exception("eglMakeCurrent 失败: 0x"
                    + Integer.toHexString(EGL14.eglGetError()));
        }
    }

    private void initProgram() throws Exception {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] != GLES20.GL_TRUE) {
            throw new Exception("GL program 链接失败: "
                    + GLES20.glGetProgramInfoLog(program));
        }
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);

        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex");
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uTexLoc = GLES20.glGetUniformLocation(program, "sTex");
    }

    private static int compileShader(int type, String source) throws Exception {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new Exception("shader 编译失败: " + log);
        }
        return shader;
    }

    private void initTexture(Handler handler) {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        oesTexture = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        cameraTexture = new SurfaceTexture(oesTexture);
        cameraTexture.setDefaultBufferSize(captureW, captureH);
        cameraSurface = new Surface(cameraTexture);
        cameraTexture.setOnFrameAvailableListener(this, handler);
    }

    /**
     * 把旋转 / 裁切叠加到 SurfaceTexture 的变换矩阵上。
     * 裁切模式：从横屏画面中心取 9:16（或其他目标比例）区域，保持画面正立，
     * 适用于手机横放却选择竖屏输出的场景；旋转模式适用于手机本身竖放。
     */
    private void buildRotationMatrix() {
        float half = 0.5f;
        Matrix.setIdentityM(rotMatrix, 0);
        Matrix.translateM(rotMatrix, 0, half, half, 0f);
        if (cropToFill) {
            float cropW = captureH * (float) outW / outH;
            float sx = Math.min(1f, cropW / captureW);
            Matrix.scaleM(rotMatrix, 0, sx, 1f, 1f);
            Log.i(TAG, "crop mode: capture=" + captureW + "x" + captureH
                    + " out=" + outW + "x" + outH + " sx=" + sx);
        } else {
            Matrix.rotateM(rotMatrix, 0, rotationDegrees, 0f, 0f, 1f);
        }
        Matrix.translateM(rotMatrix, 0, -half, -half, 0f);
    }

    @Override
    public synchronized void onFrameAvailable(SurfaceTexture st) {
        try {
            makeCurrent(encoderEglSurface);
            st.updateTexImage();
            st.getTransformMatrix(stMatrix);
            Matrix.multiplyMM(finalMatrix, 0, stMatrix, 0, rotMatrix, 0);
            draw(outW, outH);
            EGL14.eglSwapBuffers(display, encoderEglSurface);

            if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
                if (EGL14.eglMakeCurrent(display, previewEglSurface,
                        previewEglSurface, context)) {
                    draw(outW, outH);
                    EGL14.eglSwapBuffers(display, previewEglSurface);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "render frame failed", e);
        }
    }

    private void draw(int width, int height) {
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture);
        GLES20.glUniform1i(uTexLoc, 0);
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, finalMatrix, 0);

        GLES20.glEnableVertexAttribArray(aPosLoc);
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuffer);
        GLES20.glEnableVertexAttribArray(aTexLoc);
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuffer);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPosLoc);
        GLES20.glDisableVertexAttribArray(aTexLoc);
    }

    synchronized void release() {
        releasePreviewSurface();
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, encoderEglSurface);
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context);
            }
            EGL14.eglTerminate(display);
        }
        encoderEglSurface = EGL14.EGL_NO_SURFACE;
        context = EGL14.EGL_NO_CONTEXT;
        display = EGL14.EGL_NO_DISPLAY;

        if (cameraTexture != null) {
            cameraTexture.setOnFrameAvailableListener(null);
            cameraTexture.release();
            cameraTexture = null;
        }
        if (cameraSurface != null) {
            cameraSurface.release();
            cameraSurface = null;
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program);
            program = 0;
        }
        if (oesTexture != 0) {
            GLES20.glDeleteTextures(1, new int[]{oesTexture}, 0);
            oesTexture = 0;
        }
    }

    /** 旋转后内容的宽高比：90/270 度会交换宽高。 */
    private static float contentAspect(float rotation, int captureW, int captureH) {
        int r = ((Math.round(rotation) % 360) + 360) % 360;
        boolean swapped = r == 90 || r == 270;
        return swapped ? (float) captureH / captureW : (float) captureW / captureH;
    }

    private static float quadScaleX(float rotation, int captureW, int captureH,
                                    int outW, int outH) {
        float content = contentAspect(rotation, captureW, captureH);
        float window = (float) outW / outH;
        return content > window ? 1f : content / window;
    }

    private static float quadScaleY(float rotation, int captureW, int captureH,
                                    int outW, int outH) {
        float content = contentAspect(rotation, captureW, captureH);
        float window = (float) outW / outH;
        return content > window ? window / content : 1f;
    }

    private static FloatBuffer toBuffer(float[] data) {
        FloatBuffer b = ByteBuffer.allocateDirect(data.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(data).position(0);
        return b;
    }
}
