package com.antigravity.remoteapp

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlin.math.floor

/**
 * Shared per-pixel aurora + water-ripple renderer (AGSL RuntimeShader on API 33+).
 *
 * Ported from the user's GLSL "aurora peaks + external ripple" shader:
 *  - Two opposing aurora layers with wide ordered/chaotic peaks and hard beams.
 *  - Ambient water drops scheduled in Kotlin plus up to 4 external ripple
 *    events passed through uRipple0..uRipple3 (dropX, startTime, strength, speed).
 *  - Output is premultiplied transparent RGBA (density clamped to 0.17..0.38),
 *    designed to overlay white UI / WebView without hiding underlying content.
 *  - API < 33 or AGSL failure falls back to a smooth vertical gradient bloom.
 */
internal class VerticalAuraRenderer {
    companion object {
        const val FLOW_CYCLE_MS = 9000L
        const val RENDER_SCALE = 0.4f
        private const val TAG = "VerticalAuraRenderer"
        private const val MIN_VISIBLE_REVEAL = 0.0005f
        private val EPOCH_MS = SystemClock.elapsedRealtime()

        /** Continuous seconds clock shared by shader time and ripple start times. */
        fun nowSeconds(): Float = (SystemClock.elapsedRealtime() - EPOCH_MS) / 1000f
    }

    private val backend: Backend =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AgslBackend()
        } else {
            SoftBackend()
        }

    // 4 ring-buffer slots, each (dropX, startTimeSec, strength, speedScale).
    private val ripples = floatArrayOf(
        0.5f, -10f, 0f, 1f,
        0.5f, -10f, 0f, 1f,
        0.5f, -10f, 0f, 1f,
        0.5f, -10f, 0f, 1f
    )
    private var nextRippleSlot = 0
    private var nextAmbientCid = -1

    /** Replicates GLSL hash21 semantics (a = first arg, b = second arg). */
    private fun hash01(a: Float, b: Float): Float {
        var px = a * 123.34f
        var py = b * 456.21f
        px -= floor(px)
        py -= floor(py)
        val d = px * (px + 45.32f) + py * (py + 45.32f)
        px += d
        py += d
        val v = px * py
        return v - floor(v)
    }

    private fun addRippleEvent(xNorm: Float, startTime: Float, strength: Float, speed: Float) {
        val base = nextRippleSlot * 4
        ripples[base] = xNorm.coerceIn(0f, 1f)
        ripples[base + 1] = startTime
        ripples[base + 2] = strength.coerceAtLeast(0f)
        ripples[base + 3] = speed.coerceAtLeast(0.25f)
        nextRippleSlot = (nextRippleSlot + 1) and 3
    }

    /** Trigger one external water-drop ripple at normalized x (0..1). */
    fun triggerRipple(xNorm: Float, strength: Float = 1.15f, speed: Float = 1.0f) {
        addRippleEvent(xNorm, nowSeconds(), strength, speed)
    }

    /** Schedule ambient water drops with the same formula as the old AGSL ambientDrop. */
    private fun scheduleAmbient(time: Float) {
        val p = 5.2f
        val id = floor(time / p).toInt()
        if (nextAmbientCid < 0) {
            nextAmbientCid = maxOf(0, id - 1)
        }
        if (nextAmbientCid < id - 2) {
            nextAmbientCid = maxOf(nextAmbientCid, id - 1)
        }
        while (nextAmbientCid <= id) {
            val cid = nextAmbientCid
            val delay = if (cid == 0) 0.6f else hash01(cid.toFloat(), 2.3f) * (p * 0.45f)
            val dropX = 0.15f + 0.70f * hash01(cid * 1.7f + 3.1f, 6.7f)
            val str = 0.75f + 0.40f * hash01(cid * 2.3f + 7.9f, 9.1f)
            val startTime = cid * p + delay
            if (time < startTime) break
            if (time - startTime <= 3.6f) {
                addRippleEvent(dropX, startTime, str, 1.0f)
            }
            nextAmbientCid++
        }
    }

    /**
     * Depth (in units of the glow's height) of a downward-dipping circular-arc top edge:
     * 0 = flat top (cat page), >0 = edges higher than the centre (conversations pull-to-refresh).
     */
    var arcDepth: Float = 0f

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: Float,
        reveal: Float,
        pull: Float,
        grow: Float = 1f,
        disperse: Float = 0f
    ) {
        if (width <= 0f || height <= 0f) return
        val strength = reveal.coerceIn(0f, 1f)
        val growth = grow.coerceIn(0f, 1f)
        if (strength <= MIN_VISIBLE_REVEAL || growth <= MIN_VISIBLE_REVEAL) return
        scheduleAmbient(time)
        backend.draw(canvas, width, height, time, strength, pull.coerceIn(0f, 1f), growth, disperse.coerceIn(0f, 1f), arcDepth.coerceIn(0f, 0.6f), ripples)
    }

    private interface Backend {
        fun draw(
            canvas: Canvas,
            width: Float,
            height: Float,
            time: Float,
            reveal: Float,
            pull: Float,
            grow: Float,
            disperse: Float,
            arc: Float,
            ripples: FloatArray
        )
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private class AgslBackend : Backend {
        private val fallback = SoftBackend()
        private val shader: RuntimeShader? = try {
            RuntimeShader(AGSL_SOURCE)
        } catch (t: Throwable) {
            Log.w(TAG, "AGSL init failed; using gradient fallback", t)
            null
        }
        private val paint: Paint? = shader?.let { s ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = s
            }
        }

        override fun draw(
            canvas: Canvas,
            width: Float,
            height: Float,
            time: Float,
            reveal: Float,
            pull: Float,
            grow: Float,
            disperse: Float,
            arc: Float,
            ripples: FloatArray
        ) {
            val p = paint ?: run {
                fallback.draw(canvas, width, height, time, reveal, pull, grow, disperse, arc, ripples)
                return
            }
            val runtimeShader = p.shader as? RuntimeShader ?: run {
                fallback.draw(canvas, width, height, time, reveal, pull, grow, disperse, arc, ripples)
                return
            }
            runtimeShader.setFloatUniform("uSize", width, height)
            runtimeShader.setFloatUniform("uTime", time)
            runtimeShader.setFloatUniform("uReveal", reveal)
            runtimeShader.setFloatUniform("uPull", pull)
            runtimeShader.setFloatUniform("uGrow", grow)
            runtimeShader.setFloatUniform("uDisperse", disperse)
            runtimeShader.setFloatUniform("uArc", arc)
            runtimeShader.setFloatUniform("uRipple0", ripples[0], ripples[1], ripples[2], ripples[3])
            runtimeShader.setFloatUniform("uRipple1", ripples[4], ripples[5], ripples[6], ripples[7])
            runtimeShader.setFloatUniform("uRipple2", ripples[8], ripples[9], ripples[10], ripples[11])
            runtimeShader.setFloatUniform("uRipple3", ripples[12], ripples[13], ripples[14], ripples[15])
            canvas.drawRect(0f, 0f, width, height, p)
        }

        companion object {
            // AGSL port of the user's GLSL shader. Tunables live inside the functions:
            // SPEED=0.63, PEAK_COUNT=0.25, EDGE_HARDNESS=0.86, BEAM_STRENGTH=1.15,
            // RIPPLE_STRENGTH=1.00, DENSITY_MIN=0.17, DENSITY_MAX=0.38.
            private const val AGSL_SOURCE = """
uniform float2 uSize;
uniform float uTime;
uniform float uReveal;
uniform float uPull;
uniform float uGrow;
uniform float uDisperse;
uniform float uArc;
uniform float4 uRipple0;
uniform float4 uRipple1;
uniform float4 uRipple2;
uniform float4 uRipple3;

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += float2(dot(p, p + float2(45.32, 45.32)));
    return fract(p.x * p.y);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + float2(1.0, 0.0));
    float c = hash21(i + float2(0.0, 1.0));
    float d = hash21(i + float2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm2(float2 p) {
    float v = 0.5 * noise(p);
    p = float2(0.8776 * p.x - 0.4794 * p.y, 0.4794 * p.x + 0.8776 * p.y) * 2.02;
    v = v + 0.375 * noise(p);
    return v;
}

float3 softClip(float3 v, float3 limit) {
    return limit * v / (limit + abs(v));
}

float3 evalRipple(float ux, float rawT, float4 evt) {
    if (evt.y < -0.5 || evt.z <= 0.001) {
        return float3(0.0, 0.0, 0.0);
    }
    float age = rawT - evt.y;
    if (age <= 0.0 || age > 3.6) {
        return float3(0.0, 0.0, 0.0);
    }
    float dx = ux - evt.x;
    float dist = abs(dx);
    float dir = dx / sqrt(dx * dx + 0.0008);
    float spd = max(evt.w, 0.25);
    float front = age * 0.48 * spd;
    float attack = smoothstep(0.0, 0.06, age);
    float timeDecay = exp(-age * 1.48);
    float packetWidth = 0.08 + age * 0.095;
    float ringDelta = (dist - front) / packetWidth;
    float ringEnv = exp(-ringDelta * ringDelta);
    float causal = 1.0 - smoothstep(front - 0.02, front + 0.14, dist);
    float env = attack * timeDecay * ringEnv * causal * evt.z;
    float phase = (dist - front) * 24.0;
    float warp = dir * sin(phase) * env;
    float lift = cos(phase) * env;
    float splash = exp(-dist * dist / 0.007) * attack * exp(-age * 5.2) * evt.z;
    float flash = max(cos(phase), 0.0) * env + splash * 0.85;
    return float3(warp, lift, flash);
}

float3 getExternalRipples(float ux, float rawT) {
    float3 r = evalRipple(ux, rawT, uRipple0);
    r += evalRipple(ux, rawT, uRipple1);
    r += evalRipple(ux, rawT, uRipple2);
    r += evalRipple(ux, rawT, uRipple3);
    float rippleStrength = 1.00;
    return softClip(r * rippleStrength, float3(1.15, 1.15, 1.35));
}

float2 auroraLayer(
    float2 uv,
    float t,
    float seed,
    float scale,
    float phaseOff,
    float densityWave,
    float3 ripple,
    float disperse
) {
    float peakCount = 0.25;
    float edgeHardness = mix(0.86, 0.12, clamp(disperse, 0.0, 1.0));
    float beamStrength = 1.15;

    float y = max(uv.y, 0.0);
    float ux = uv.x + ripple.x * 0.095;
    float x = ux * scale * peakCount;

    float regularSway = sin(x * 4.2 - t * 0.72 + seed * 1.7) * 0.044;
    float chaosWarp = (noise(float2(x * 1.45 + t * 0.24 + seed, t * 0.18 + seed * 2.1)) - 0.5) * mix(0.13, 0.85, clamp(disperse, 0.0, 1.0));
    float xw = x + regularSway + chaosWarp;

    float orderedWave = 0.5 + 0.5 * sin(xw * 8.6 - t * 0.62 + phaseOff);
    float disorder = fbm2(float2(xw * 1.75 + t * 0.22 + seed * 3.1, t * 0.16 + seed));
    float peakRaw = orderedWave * 0.65 + disorder * 0.40 + ripple.y * 0.22;

    float cutCenter = mix(0.53, 0.44, densityWave);
    float softBand = mix(0.18, 0.072, edgeHardness);
    float peak = smoothstep(cutCenter - softBand, cutCenter + softBand, peakRaw);

    float heightMod = 0.80
        + 0.20 * sin(xw * 4.0 + t * 0.45 + seed * 1.3)
        + 0.30 * (noise(float2(xw * 1.9 - t * 0.26 + seed * 5.3, t * 0.18)) - 0.5)
        + ripple.y * 0.36 + ripple.z * 0.36;
    heightMod = clamp(heightMod, 0.58, 1.75);

    float bWave = 0.5 + 0.5 * sin(xw * 18.0 - t * 0.78 + seed * 4.1);
    float nb1 = noise(float2(xw * 11.5 - t * 0.52 + seed * 7.3, t * 0.24 + seed));
    float nb2 = noise(float2(xw * 22.0 + t * 0.68 + seed * 13.7, t * 0.30 + seed * 2.1));
    float ridge1 = 1.0 - abs((nb1 * 0.72 + bWave * 0.28) * 2.0 - 1.0);
    float ridge2 = 1.0 - abs(nb2 * 2.0 - 1.0);

    float beamHard = mix(0.15, 0.062, edgeHardness);
    float subBeams = smoothstep(0.76 - beamHard, 0.76 + beamHard, ridge1) * 0.85
        + smoothstep(0.83 - beamHard, 0.83 + beamHard, ridge2) * 0.58;

    float peakBeams = clamp(
        smoothstep(0.16, 0.70, peak) * subBeams + ripple.z * (0.34 + 0.60 * subBeams),
        0.0,
        1.0
    );

    float peakShape = pow(max(peak, 0.0001), 1.15 + y * 8.0);
    peakShape = smoothstep(0.05, mix(0.82, 0.50, edgeHardness), peakShape);

    float beamShape = pow(max(peakBeams, 0.0001), 1.05 + y * 5.2);
    beamShape = smoothstep(0.04, mix(0.78, 0.45, edgeHardness), beamShape);

    float vertSpread = mix(1.0, 0.42, clamp(disperse, 0.0, 1.0));
    float fadePeak = exp(-y * mix(9.2, 3.1, peak) * vertSpread / heightMod);
    float fadeBeam = exp(-y * mix(8.0, 2.0, clamp(peak * 0.55 + subBeams * 0.48 + ripple.z * 0.35, 0.0, 1.0)) * vertSpread / heightMod);

    float beamBoost = beamStrength * (1.0 + ripple.z * 0.42);
    return float2(peakShape * fadePeak, beamShape * fadeBeam * beamBoost);
}

half4 main(float2 fragCoord) {
    float reveal = clamp(uReveal, 0.0, 1.0);
    float grow = clamp(uGrow, 0.0, 1.0);
    if (reveal <= 0.0005 || grow <= 0.0005) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }
    float disperse = clamp(uDisperse, 0.0, 1.0);
    if (disperse >= 0.999) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }
    float disperseFade = 1.0 - smoothstep(0.0, 1.0, disperse);
    float speed = 0.63;
    float densityMin = 0.17;
    float densityMax = 0.38;

    float w = max(uSize.x, 1.0);
    float h = max(uSize.y, 1.0);
    // Android AGSL: flip y so 0 = bottom edge, 1 = top edge (same as Shadertoy uv.y).
    float2 uv = float2(fragCoord.x / w, 1.0 - fragCoord.y / h);
    // Confine aurora + ripple glow to the bottom third; fade smoothly to zero.
    float heightLimit = 1.0 / 3.0;
    if (uv.y >= heightLimit) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }
    float yNorm = clamp(uv.y / heightLimit, 0.0, 1.0);
    // Bottom-up growth: a soft crest climbs from the bottom edge to the full third,
    // while the aurora pattern itself drifts slightly upward as it matures.
    float growFront = grow * 1.15;
    float growEdgeStart = max(growFront - 0.28, 0.0);
    // Concave (downward-dipping) arc top edge: shift y by a circular bulge, largest at x=0.5.
    float arcC = uv.x * 2.0 - 1.0;
    float yEdge = yNorm + uArc * sqrt(max(1.0 - arcC * arcC, 0.0));
    float growMask = 1.0 - smoothstep(growEdgeStart, growFront, yEdge);
    if (growMask <= 0.0005) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }
    float yShape = yNorm + (1.0 - grow) * 0.12;
    float rawT = uTime;
    float t = rawT * speed;

    float densityWave = clamp(
        0.50 + 0.34 * sin(t * 0.46) + 0.28 * (noise(float2(t * 0.21, 4.7)) - 0.5),
        0.0,
        1.0
    );
    float pullGain = mix(0.86, 1.0, clamp(uPull, 0.0, 1.0));

    float3 rip = getExternalRipples(uv.x, rawT);

    float2 l1 = auroraLayer(float2(uv.x, yShape), t, 1.2, 0.84, 0.0, densityWave, rip, disperse);
    float2 l2 = auroraLayer(float2(uv.x + 0.19, yShape), t * 0.84 + 1.9, 3.5, 1.04, 3.14159, densityWave, rip, disperse) * 0.78;

    float peakSum = max(l1.x, l2.x) + 0.26 * min(l1.x, l2.x);
    float beamSum = max(l1.y, l2.y) + 0.25 * min(l1.y, l2.y);

    float baseGlow = exp(-yShape * 9.0) * mix(0.15, 0.23, densityWave)
        + rip.z * exp(-yShape * 5.8) * 0.14;

    float3 cBase = float3(0.30, 0.74, 0.99);
    float3 cBeam = float3(0.04, 0.58, 0.98);
    float3 cTop = float3(0.46, 0.64, 0.99);

    float beamRatio = clamp(beamSum / max(peakSum + beamSum, 0.001), 0.0, 1.0);
    float3 tint = mix(cBase, cBeam, beamRatio * 0.85);
    tint = mix(tint, cTop, smoothstep(0.08, 0.46, yShape) * 0.55);

    float rawSignal = peakSum * 0.52 + beamSum * 0.76 + baseGlow;
    float floorMask = exp(-yShape * 5.5) * (1.0 - smoothstep(0.0, 0.50, yShape));
    float lowerFloor = floorMask * densityMin;
    float dynamicGain = mix(0.80, 1.20, densityWave) * pullGain;

    float heightFade = 1.0 - smoothstep(mix(0.74, 0.58, disperse), 1.0, yEdge);
    float alpha = lowerFloor + (densityMax - lowerFloor) * (1.0 - exp(-rawSignal * dynamicGain));
    alpha = clamp(alpha * reveal * heightFade * growMask * disperseFade, 0.0, densityMax);

    // Diffuse blue glow using the same aurora palette; widens and dissipates on exit.
    float mistNoise = 0.70 + 0.30 * fbm2(float2(uv.x * 3.2 + t * 0.14, yNorm * 2.6 - t * 0.09));
    float mistSpread = exp(-yNorm * mix(3.4, 1.25, disperse));
    float mistBreath = 0.84 + 0.16 * sin(t * 0.85 + uv.x * 3.2);
    float mistGrow = mix(0.45, 1.0, smoothstep(0.0, 0.62, grow));
    float mistAlpha = clamp(
        0.215 * (0.62 + 0.38 * clamp(uPull, 0.0, 1.0)) * mistSpread * mistNoise * mistBreath * mistGrow * heightFade * reveal * disperseFade,
        0.0,
        0.24
    );
    float3 mistColor = mix(cBase, cBeam, 0.25);

    // Premultiplied RGBA overlay over white UI.
    float3 prem = tint * alpha + mistColor * mistAlpha;
    float outAlpha = clamp(alpha + mistAlpha, 0.0, 0.58);
    return half4(half(prem.x), half(prem.y), half(prem.z), half(outAlpha));
}
"""
        }
    }

    /** API < 33 fallback: smooth multi-stop vertical gradient bloom only. */
    private class SoftBackend : Backend {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(
            canvas: Canvas,
            width: Float,
            height: Float,
            time: Float,
            reveal: Float,
            pull: Float,
            grow: Float,
            disperse: Float,
            arc: Float,
            ripples: FloatArray
        ) {
            val visible = (reveal * reveal * (3f - 2f * reveal)).coerceIn(0f, 1f)
            val grown = (grow * grow * (3f - 2f * grow)).coerceIn(0f, 1f)
            val disp = disperse.coerceIn(0f, 1f)
            val disperseFade = 1f - disp * disp * (3f - 2f * disp)
            if (visible <= 0f || grown <= 0f || disperseFade <= 0.001f) return
            val extent = (height * (0.26f + 0.105f * pull) * (0.42f + 0.58f * visible) * (0.18f + 0.82f * grown) * (1f + 0.35f * disp)).coerceAtMost(height / 3f)
            if (extent <= 0.5f) return
            val top = height - extent
            val aBase = (0.54f * visible * (0.35f + 0.65f * grown) * disperseFade * 255f).toInt().coerceIn(0, 255)
            val colors = intArrayOf(
                Color.argb((aBase * 0.92f).toInt().coerceIn(0, 255), 56, 189, 248),
                Color.argb((aBase * 0.66f).toInt().coerceIn(0, 255), 96, 165, 250),
                Color.argb((aBase * 0.34f).toInt().coerceIn(0, 255), 186, 230, 253),
                Color.argb(0, 224, 242, 254)
            )
            paint.shader = LinearGradient(
                0f, height, 0f, top,
                colors, floatArrayOf(0f, 0.32f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, top, width, height, paint)
            // Diffuse blue glow matching the AGSL palette; expands and dissipates at end.
            val mistExtent = (height * (0.34f + 0.08f * pull) * (1f + 0.25f * disp)).coerceAtMost(height / 3f)
            val mistTop = height - mistExtent
            val mistAlpha = (0.215f * (0.62f + 0.38f * pull.coerceIn(0f, 1f)) * visible * disperseFade * 255f)
                .toInt().coerceIn(0, 255)
            if (mistAlpha > 0) {
                paint.shader = LinearGradient(
                    0f, height, 0f, mistTop,
                    intArrayOf(
                        Color.argb(mistAlpha, 60, 179, 252),
                        Color.argb((mistAlpha * 0.55f).toInt().coerceIn(0, 255), 60, 179, 252),
                        Color.argb(0, 60, 179, 252)
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, mistTop, width, height, paint)
            }
        }
    }
}
