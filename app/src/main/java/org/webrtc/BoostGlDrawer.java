package org.webrtc;

import android.opengl.GLES20;

/**
 * WebRTC's {@link GlRectDrawer} plus two parent-unit extras:
 *
 * <ul>
 *   <li>digital brightening (stage B of the brightness control) in the fragment shader:
 *       {@code out = 1 - (1 - in)^gain} per R, G, B channel, the same curve as
 *       {@code de.mohrin.babyphone.light.DisplayBoost} (used for the look-back replay). The gain
 *       is read for every frame from {@link GainSource}, so a slider change applies with the next
 *       frame without re-initialising the renderer;</li>
 *   <li>digital zoom: {@link ZoomSource} may replace the frame's texture matrix (also per frame),
 *       so only a part of the picture fills the view.</li>
 * </ul>
 *
 * <p>Lives in package {@code org.webrtc} only because {@link GlGenericDrawer} is package-private
 * in the WebRTC library; written in Java so a public class may extend it.
 */
public class BoostGlDrawer extends GlGenericDrawer {
    /** Supplies the current gain (1 = unchanged). Called on the renderer thread. */
    public interface GainSource {
        float gain();
    }

    /**
     * Returns the texture matrix to draw with: the given one (no zoom) or a new one. Called on the
     * renderer thread; must not modify its argument.
     */
    public interface ZoomSource {
        float[] apply(float[] texMatrix);
    }

    private static final String FRAGMENT_SHADER =
            "uniform float boost;\n"
            + "void main() {\n"
            + "  vec4 c = sample(tc);\n"
            + "  vec3 v = clamp(c.rgb, 0.0, 1.0);\n"
            + "  gl_FragColor = vec4(1.0 - pow(1.0 - v, vec3(boost)), c.a);\n"
            + "}\n";

    private static final class Callbacks implements ShaderCallbacks {
        private final GainSource source;
        private int boostLocation = -1;

        Callbacks(GainSource source) {
            this.source = source;
        }

        @Override
        public void onNewShader(GlShader shader) {
            boostLocation = shader.getUniformLocation("boost");
        }

        @Override
        public void onPrepareShader(GlShader shader, float[] texMatrix, int frameWidth, int frameHeight,
                int viewportWidth, int viewportHeight) {
            float g = source.gain();
            if (!(g >= 1f)) g = 1f; // also NaN
            if (boostLocation >= 0) GLES20.glUniform1f(boostLocation, g);
        }
    }

    private final ZoomSource zoom;

    public BoostGlDrawer(GainSource source) {
        this(source, null);
    }

    public BoostGlDrawer(GainSource source, ZoomSource zoom) {
        super(FRAGMENT_SHADER, new Callbacks(source));
        this.zoom = zoom;
    }

    private float[] zoomed(float[] texMatrix) {
        if (zoom == null) return texMatrix;
        float[] m = zoom.apply(texMatrix);
        return m != null ? m : texMatrix;
    }

    @Override
    public void drawOes(int oesTextureId, float[] texMatrix, int frameWidth, int frameHeight,
            int viewportX, int viewportY, int viewportWidth, int viewportHeight) {
        super.drawOes(oesTextureId, zoomed(texMatrix), frameWidth, frameHeight,
                viewportX, viewportY, viewportWidth, viewportHeight);
    }

    @Override
    public void drawRgb(int textureId, float[] texMatrix, int frameWidth, int frameHeight,
            int viewportX, int viewportY, int viewportWidth, int viewportHeight) {
        super.drawRgb(textureId, zoomed(texMatrix), frameWidth, frameHeight,
                viewportX, viewportY, viewportWidth, viewportHeight);
    }

    @Override
    public void drawYuv(int[] yuvTextures, float[] texMatrix, int frameWidth, int frameHeight,
            int viewportX, int viewportY, int viewportWidth, int viewportHeight) {
        super.drawYuv(yuvTextures, zoomed(texMatrix), frameWidth, frameHeight,
                viewportX, viewportY, viewportWidth, viewportHeight);
    }
}
