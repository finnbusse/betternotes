package de.finnbusse.betternotes.feature.welcome.ink

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * The ink of the welcome as light: a drawing program for the graphics chip (Android 13 and later). It gets the page as [content] and
 * draws the ink over it: a surface that mirrors a window, blue where light goes through it, and a drop that bends what lies below.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class InkShader private constructor(private val shader: RuntimeShader) {
    private val four = FloatArray(4)
    private val three = FloatArray(3)

    /** The picture of [ink] now, over a layer of [width] x [height] px. */
    fun effect(ink: InkWell, colors: InkColors, width: Float, height: Float): RenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("u", ink.unit)
        // The waves come round after some hours only; a small number keeps their steps fine.
        shader.setFloatUniform("time", ink.time % 3600f)
        shader.setFloatUniform("paper", colors.paper)
        shader.setFloatUniform("deep", colors.deep)
        shader.setFloatUniform("royal", colors.royal)
        shader.setFloatUniform("shine", colors.shine)
        shader.setFloatUniform("dark", colors.dark)
        ink.body(four)
        shader.setFloatUniform("body", four)
        ink.drop(four)
        shader.setFloatUniform("ballA", four)
        ink.bulge(four)
        shader.setFloatUniform("ballB", four)
        ink.stretch(three)
        shader.setFloatUniform("pull", three)
        ink.ring(four)
        shader.setFloatUniform("ring", four)
        shader.setFloatUniform("sway", ink.sway)
        shader.setFloatUniform("calm", ink.swell)
        shader.setFloatUniform("open", if (ink.isOpen) 1f else 0f)
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    companion object {
        /** Null where the device cannot do it: then the ink is painted ([PaintedInk]). */
        fun create(): InkShader? = try {
            InkShader(RuntimeShader(SOURCE))
        } catch (e: RuntimeException) {
            Log.w("BnInk", "no shader", e)
            null
        }

        const val SOURCE = """
uniform shader content;
uniform float2 size;
uniform float u;          // px of one unit
uniform float time;
uniform float3 paper;
uniform float3 deep;
uniform float3 royal;
uniform float3 shine;
uniform float dark;       // 0 light ground, 1 dark ground
uniform float4 body;      // x, y, radius, softness of the join
uniform float4 ballA;     // x, y, radius, how clear it is
uniform float3 pull;      // which way and how much the drop is drawn out
uniform float4 ballB;
uniform float sway;
uniform float open;       // 1: there is no page round the ink
uniform float4 ring;      // x, y, age, strength of the last touch
uniform float calm;       // 1: no waves

float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

float waves(float x) {
    return (sin(x * 1.3 + time * 0.7) * 0.62 + sin(x * 2.3 - time * 1.0 + 1.0) * 0.30) * calm;
}

float join(float a, float b, float k) {
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * h * k * (1.0 / 6.0);
}

float2 drawnOut(float2 p) {
    float2 c = p - ballA.xy;
    float along = dot(c, pull.xy);
    float2 across = c - pull.xy * along;
    return pull.xy * along * (1.0 - pull.z * 0.8) + across * (1.0 + pull.z * 0.5);
}

// From the middle of the big body: below it there is ink however far down the window goes.
float2 fromBody(float2 p) {
    float2 c = p - body.xy;
    // Never quite nothing: that has no direction.
    return float2(c.x, min(c.y, -0.001));
}

float field(float2 p) {
    float2 c = fromBody(p);
    float a = atan(c.x, -c.y);
    float d = length(c) - body.z - waves(a * body.z * 1.5) * 0.022 - sway * c.x * 0.30;
    if (ballA.z > 0.0) d = join(d, length(drawnOut(p)) - ballA.z, body.w);
    if (ballB.z > 0.0) d = join(d, length(p - ballB.xy) - ballB.z, body.w);
    return d;
}

float3 surroundings(float3 r) {
    // What the ink mirrors: a wide soft window above, a slim lamp at the side, the paper below.
    float up = -r.y;
    float window = smoothstep(0.80, 0.93, up) * smoothstep(1.0, 0.97, up);
    float lamp = smoothstep(0.86, 0.95, r.x) * smoothstep(-0.7, 0.2, up);
    float floorLight = smoothstep(0.25, 1.0, -up);
    return shine * (window * 0.85 + lamp * 0.40) + royal * (smoothstep(0.1, 0.95, up) * 0.30 + floorLight * 0.55);
}

half4 main(float2 px) {
    float2 p = (px - 0.5 * size) / u;
    float e = 1.5 / u;
    float d = field(p);
    // Most of the window is page: there it is only what lies on it, with the shadow of the ink and the light that has gone through it.
    float3 outside = float3(0.0);
    if (d > -e) {
        half4 page = content.eval(px) * (1.0 - open);
        if (d > 1.1) return page;
        float near = max(d, 0.0);
        float shadow = exp(-near * 7.0) * 0.20;
        float glow = exp(-near * 4.5) * mix(0.10, 0.20, dark) + exp(-near * 26.0) * mix(0.16, 0.22, dark);
        // Both end softly where the page begins to be only page.
        float ends = smoothstep(1.1, 0.7, near);
        outside = mix(page.rgb, page.rgb * (1.0 - shadow), 1.0 - dark);
        outside = mix(outside, royal * mix(1.35, 1.0, dark), glow * ends) * (1.0 - open);
        // So fine that nobody sees it: without it the soft light would lie there in steps.
        if (d > e) return half4(half3(clamp(outside + (hash(px) - 0.5) * 0.010 * (1.0 - open), 0.0, 1.0)), 1.0 - open);
    }

    float2 g = float2(field(p + float2(e, 0.0)) - field(p - float2(e, 0.0)), field(p + float2(0.0, e)) - field(p - float2(0.0, e))) / (2.0 * e);
    float gl = max(length(g), 1e-4);
    g /= gl;

    // How round it is here: the drop as a ball, the big one as a hill.
    float wa = ballA.z > 0.0 ? exp(-max(length(drawnOut(p)) - ballA.z, 0.0) * 14.0) : 0.0;
    float wb = ballB.z > 0.0 ? exp(-max(length(p - ballB.xy) - ballB.z, 0.0) * 14.0) : 0.0;
    float under = length(fromBody(p)) - body.z;
    float wg = 0.35 * exp(-max(under, 0.0) * 14.0) + 1e-4;
    // A drop the ink comes over is ink again: first where it lies under the surface, then all of it.
    wa *= smoothstep(-0.34, -0.08, under);
    float total = wa + wb + wg;
    float round_ = (wa * ballA.z + wb * ballB.z + wg * 0.70) / total;
    float clear = clamp(wa * ballA.w / total, 0.0, 1.0) * smoothstep(-0.10, 0.04, under);

    float inside = clamp(-d / max(round_, 0.02), 0.0, 1.0);
    float s = 1.0 - inside;
    // A drop is a ball; the big surface is flat but for its edge, as liquid is that lies on something.
    float flat_ = wg / total;
    float lean = pow(s, mix(1.0, 3.6, flat_));
    // Where two bodies flow into each other neither side wins, and the surface lies flat.
    float2 nxy = g * lean * smoothstep(0.15, 0.95, gl);

    // Slow swell on the big surface and the ring of a touch.
    float2 q = p * 2.2;
    nxy += float2(sin(q.x * 2.0 + q.y * 1.3 + time * 0.8) + 0.5 * sin(q.y * 4.1 - time * 1.1),
                  sin(q.y * 2.4 - q.x * 1.7 - time * 0.7) + 0.5 * sin(q.x * 3.7 + time * 0.9)) * 0.016 * calm * (1.0 - clear * 0.7);
    float2 toRing = p - ring.xy;
    float rl = sqrt(dot(toRing, toRing) + 0.012);
    float wave = sin((rl - ring.z * 0.75) * 21.0) * exp(-abs(rl - ring.z * 0.75) * 4.5) * ring.w;
    nxy += toRing / rl * wave * 0.30;
    nxy.x += sway * 0.25 * (1.0 - s);
    float n2 = min(dot(nxy, nxy), 0.985);
    float3 n = float3(nxy * (n2 < dot(nxy, nxy) ? sqrt(n2 / dot(nxy, nxy)) : 1.0), sqrt(1.0 - n2));

    // What lies below: the paper with everything on it, bent where one looks through a clear drop.
    float3 through = float3(0.0);
    if (clear > 0.0) {
        float2 off = -g * clear * round_ * (0.85 * s * s * s - 0.34 * (1.0 - s) * s) * u;
        through = float3(content.eval(px + off * 1.05).r, content.eval(px + off).g, content.eval(px + off * 0.95).b);
    }

    float fresnel = pow(1.0 - n.z, 3.0);
    float3 r = reflect(float3(0.0, 0.0, -1.0), n);
    float3 light = surroundings(r);

    // The body of ink: nearly black where it is deep, royal blue where light comes through.
    float thin = pow(s, mix(3.2, 7.0, flat_));
    float3 ink = mix(deep, royal, clamp(thin * 0.80 + 0.03, 0.0, 1.0));
    ink += royal * pow(max(dot(n, normalize(float3(-0.25, 0.80, 0.30))), 0.0), 3.0) * 0.50;
    // A film of colour on the rim, as ink has it when it dries.
    float3 film = 0.5 + 0.5 * cos(6.2832 * (float3(0.0, 0.33, 0.62) + n.z * 1.6 + 0.15 * p.x));
    ink = mix(ink, ink + film * royal * 1.2, fresnel * 0.60);
    ink += royal * flat_ * 0.16 * smoothstep(0.9, 0.0, s) * (0.6 + 0.4 * sin(p.x * 1.6 + time * 0.35));
    float3 drop = ink + light * (0.35 + 0.65 * fresnel);

    // A clear one lets the page through and keeps its rim.
    float3 glass = through * mix(float3(1.0), mix(float3(1.0), royal * 1.6 + 0.35, 0.35), s) + light * (0.13 + 0.75 * fresnel) + film * royal * fresnel * 0.7 + royal * dark * 0.12 * (0.4 + s * s);
    float3 inside_ = mix(drop, glass, clear);

    float cover = smoothstep(e * 0.8, -e * 0.8, d);
    float there = max(cover, 1.0 - open);
    float3 c = mix(outside, inside_, cover);
    c += (hash(px) - 0.5) * 0.010 * there;
    return half4(half3(clamp(c, 0.0, there)), there);
}
"""
    }
}
