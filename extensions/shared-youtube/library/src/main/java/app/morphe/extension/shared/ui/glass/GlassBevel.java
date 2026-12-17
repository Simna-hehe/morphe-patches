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
                lens = new RuntimeShader(BEVEL_SHADER);
                shader = lens;
            }
            RenderNode layer = node;
            if (layer == null) {
                layer = new RenderNode("morphe-glass-bevel");
                node = layer;
            }
            lens.setFloatUniform("box", box.left, box.top, box.right, box.bottom);
            lens.setFloatUniform("radius", Math.max(0f, radius));
            lens.setFloatUniform("band", BAND * Math.min(box.width(), box.height()) / 2f);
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

    /** Strokes the bevel's light round [box] with [radius] corners, at [density]. */
    public static void shine(Canvas canvas, RectF box, float radius, float density) {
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
            made.setFloatUniform("strength", SHINE_STRENGTH);
            paint.setStrokeWidth(width);
            float r = Math.max(0f, radius - half);
            canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, r, r, paint);
        } catch (Throwable ex) {
            broken = true;
            Logger.printException(() -> "Glass bevel light failure", ex);
        }
    }
}
