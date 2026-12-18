/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.ui.glass;

import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.os.Build;

import androidx.annotation.Nullable;

import java.util.function.Consumer;

import app.morphe.extension.shared.Logger;

/**
 * A bevelled glass edge for a rounded shape, on Android 13 and newer: within a band at the rim, the backdrop is
 * pulled from further in along the edge's normal by a quarter-circle curve, so the rim bends what's behind it like
 * a rounded glass bevel, and a thin light from the top left catches the edge.
 * <p>
 * The rounded box distance, the circular falloff and the angled highlight follow the refraction and highlight in
 * Kyant0/backdrop (Apache 2.0), as used by BitChord (GPL-3.0). These shaders are written for Morphe.
 */
public final class GlassBevel {

    private static final String BEVEL_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float4 box;\n"
            + "uniform float radius;\n"
            + "uniform float band;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 mid = (box.xy + box.zw) * 0.5;\n"
            + "  float2 hs = (box.zw - box.xy) * 0.5;\n"
            + "  float2 q = abs(p - mid) - (hs - float2(radius));\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float inside = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  if (inside <= 0.0) return half4(0.0);\n"
            + "  float depth = max(0.0, -d);\n"
            + "  if (depth >= band) return content.eval(p) * inside;\n"
            + "  float2 side = sign(p - mid);\n"
            + "  float2 normal = q.x > 0.0 && q.y > 0.0 ? normalize(q) * side\n"
            + "      : (q.x > q.y ? float2(side.x, 0.0) : float2(0.0, side.y));\n"
            + "  float t = 1.0 - depth / band;\n"
            + "  float pull = (1.0 - sqrt(max(0.0, 1.0 - t * t))) * band;\n"
            + "  return content.eval(p - normal * pull) * inside;\n"
            + "}\n";

    /**
     * The lifted selection pill's lens ({@link GlassPillMotion}): within [height] of its rim the bar under it (the
     * glass and the tabs) is drawn from further in, by a quarter-circle curve up to [amount] at the edge, so the pill
     * magnifies into its rim as a drop of glass does. Toward its corners the bend splits into a spectrum, red one way
     * and violet the other, strongest on the diagonals. After Kyant0/backdrop's refraction with dispersion (Apache 2.0)
     * as BitChord's lift lens uses it: 12dp deep, 14dp strong.
     */
    private static final String PILL_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float4 box;\n"
            + "uniform float radius;\n"
            + "uniform float height;\n"
            + "uniform float amount;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 mid = (box.xy + box.zw) * 0.5;\n"
            + "  float2 hs = (box.zw - box.xy) * 0.5;\n"
            + "  float2 c = p - mid;\n"
            + "  float2 q = abs(c) - (hs - float2(radius));\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float inside = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  if (inside <= 0.0) return half4(0.0);\n"
            + "  float depth = max(0.0, -d);\n"
            + "  if (height < 0.5 || depth >= height) return content.eval(p) * inside;\n"
            // The normal off a rounder box than the pill, so it turns smoothly along the straight sides too.
            + "  float soft = min(radius * 1.5, min(hs.x, hs.y));\n"
            + "  float2 k = abs(c) - (hs - float2(soft));\n"
            + "  float2 normal = (k.x >= 0.0 || k.y >= 0.0)\n"
            + "      ? sign(c) * normalize(max(k, float2(0.0001)))\n"
            + "      : sign(c) * (k.x >= k.y ? float2(1.0, 0.0) : float2(0.0, 1.0));\n"
            + "  float t = 1.0 - depth / height;\n"
            + "  float2 bend = -normal * (1.0 - sqrt(max(0.0, 1.0 - t * t))) * amount;\n"
            + "  float2 at = p + bend;\n"
            + "  float2 split = bend * (c.x * c.y) / (hs.x * hs.y);\n"
            // Seven samples across the spectrum, each adding to the channels its colour has.
            + "  half4 o = content.eval(at + split);\n"
            + "  half4 o1 = content.eval(at + split * 0.6667);\n"
            + "  half4 o2 = content.eval(at + split * 0.3333);\n"
            + "  half4 g = content.eval(at);\n"
            + "  half4 o4 = content.eval(at - split * 0.3333);\n"
            + "  half4 o5 = content.eval(at - split * 0.6667);\n"
            + "  half4 o6 = content.eval(at - split);\n"
            + "  half r = (o.r + o1.r + o2.r) / 3.5 + o6.r / 7.0;\n"
            + "  half gr = o1.g / 7.0 + (o2.g + g.g + o4.g) / 3.5;\n"
            + "  half b = (o4.b + o5.b + o6.b) / 3.0;\n"
            + "  half a = (o.a + o1.a + o2.a + g.a + o4.a + o5.a + o6.a) / 7.0;\n"
            + "  return half4(r, gr, b, a) * inside;\n"
            + "}\n";

    private static final String SHINE_SHADER = ""
            + "uniform float4 box;\n"
            + "uniform float radius;\n"
            + "uniform float2 light;\n"
            + "uniform float strength;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 mid = (box.xy + box.zw) * 0.5;\n"
            + "  float2 hs = (box.zw - box.xy) * 0.5;\n"
            + "  float2 q = abs(p - mid) - (hs - float2(radius));\n"
            + "  float2 side = sign(p - mid);\n"
            + "  float2 normal = q.x > 0.0 && q.y > 0.0 ? normalize(q) * side\n"
            + "      : (q.x > q.y ? float2(side.x, 0.0) : float2(0.0, side.y));\n"
            + "  float a = abs(dot(normal, light)) * strength;\n"
            + "  return half4(a, a, a, a);\n"
            + "}\n";

    /** How deep the bevel reaches, as a share of the shape's half height: BitChord's 24dp over its 64dp bar. */
    private static final float BAND = 0.75f;
    private static final float SHINE_STRENGTH = 0.5f;
    private static final float SHINE_WIDTH_DP = 0.75f;

    private static boolean broken;

    /** Whether this draws the lifted indicator's lens ({@link #PILL_SHADER}) rather than the bevel. */
    private final boolean pill;
    private float lensHeight, lensAmount;

    public GlassBevel() {
        this(false);
    }

    public GlassBevel(boolean pill) {
        this.pill = pill;
    }

    @Nullable private RuntimeShader shader;
    @Nullable private RenderNode node;
    @Nullable private static RuntimeShader shine;
    @Nullable private static Paint shinePaint;

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    }

    /**
     * Draws what [backdrop] draws, [width] by [height], through the bevel of [box] with [radius] corners.
     * Returns false, having drawn nothing, where the bevel can't be drawn.
     */
    public boolean draw(Canvas canvas, int width, int height, RectF box, float radius, Consumer<Canvas> backdrop) {
        if (broken || !supported() || width <= 0 || height <= 0 || !canvas.isHardwareAccelerated()) return false;
        try {
            RuntimeShader lens = shader;
            if (lens == null) {
                lens = new RuntimeShader(pill ? PILL_SHADER : BEVEL_SHADER);
                shader = lens;
            }
            RenderNode layer = node;
            if (layer == null) {
                layer = new RenderNode("morphe-glass-bevel");
                node = layer;
            }
            lens.setFloatUniform("box", box.left, box.top, box.right, box.bottom);
            lens.setFloatUniform("radius", Math.max(0f, radius));
            if (pill) {
                lens.setFloatUniform("height", lensHeight);
                lens.setFloatUniform("amount", lensAmount);
            } else {
                lens.setFloatUniform("band", BAND * Math.min(box.width(), box.height()) / 2f);
            }
            layer.setPosition(0, 0, width, height);
            layer.setRenderEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"));
            Canvas recording = layer.beginRecording(width, height);
            try {
                backdrop.accept(recording);
            } finally {
                layer.endRecording();
            }
            canvas.drawRenderNode(layer);
            return true;
        } catch (Throwable ex) {
            broken = true;
            Logger.printException(() -> "Glass bevel failure", ex);
            return false;
        }
    }

    /** As {@link #draw}, through the lifted indicator's lens, [height] deep and [amount] strong at the rim. */
    public boolean drawLens(Canvas canvas, int width, int height, RectF box, float radius, float lensHeight,
                            float lensAmount, Consumer<Canvas> backdrop) {
        this.lensHeight = lensHeight;
        this.lensAmount = lensAmount;
        return draw(canvas, width, height, box, radius, backdrop);
    }

    /** Strokes the bevel's light round [box] with [radius] corners, at [density]. */
    public static void shine(Canvas canvas, RectF box, float radius, float density) {
        shine(canvas, box, radius, density, 1f);
    }

    /** As {@link #shine(Canvas, RectF, float, float)}, at [alpha] of its strength. */
    public static void shine(Canvas canvas, RectF box, float radius, float density, float alpha) {
        if (alpha <= 0f) return;
        if (broken || !supported() || !canvas.isHardwareAccelerated()) return;
        try {
            RuntimeShader made = shine;
            Paint paint = shinePaint;
            if (made == null || paint == null) {
                made = new RuntimeShader(SHINE_SHADER);
                paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setStyle(Paint.Style.STROKE);
                paint.setBlendMode(BlendMode.PLUS);
                paint.setShader(made);
                shine = made;
                shinePaint = paint;
            }
            float width = Math.max(1f, SHINE_WIDTH_DP * density);
            float half = width / 2f;
            made.setFloatUniform("box", box.left, box.top, box.right, box.bottom);
            made.setFloatUniform("radius", Math.max(0f, radius));
            // A light from the top left, at 45 degrees.
            made.setFloatUniform("light", -0.70710677f, -0.70710677f);
            made.setFloatUniform("strength", SHINE_STRENGTH * Math.min(1f, alpha));
            paint.setStrokeWidth(width);
            float r = Math.max(0f, radius - half);
            canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, r, r, paint);
        } catch (Throwable ex) {
            broken = true;
            Logger.printException(() -> "Glass bevel light failure", ex);
        }
    }
}
