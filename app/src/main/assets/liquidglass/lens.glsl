// Single-shelf specialization of Liquid Glass Studio's final material pass.
// GLSL ES 1.00. Geometry, lighting and color functions retain upstream units.
precision highp float;
varying vec2 v_uv;
uniform sampler2D u_bg, u_blurredBg;
uniform vec2 u_resolution, u_mouseSpring, u_renderOrigin;
uniform float u_dpr, u_shapeWidth, u_shapeHeight, u_shapeRadius;
uniform vec4 u_blurRegion;
uniform vec2 u_flatHalfSize;
uniform vec4 u_cornerHorizontal, u_cornerVertical;
uniform int u_showShape1;
uniform float u_mergeRate;
uniform float u_refThickness, u_refFactor, u_refDispersion, u_glareAngle;
uniform vec4 u_quarter[33];
uniform int u_segments;
uniform float u_glareFactor, u_fresnelFactor, u_refDistance, u_rimLight;
uniform float u_shiftPrecision, u_magnitudeScale;
const float PI = 3.14159265359;
struct Optics {
    vec2 shift;
    float magnitude;
    float fresnel;
    float glare;
    float shade;
    float rim;
    float coverage;
};

#ifndef BUILD_OPTICS
#include './lib/color.glsl'
#endif
#ifndef SAMPLE_OPTICS
#include './lib/sdf.glsl'
float distanceAt(vec2 pixel) {
    vec2 p1 = (vec2(0,0) - u_resolution * 0.5) / u_resolution.y;
    vec2 p2 = (vec2(0,0) - u_mouseSpring) / u_resolution.y;
    return mainSDF(p1,p2,pixel);
}

// All four quadrants share the same curve. The doubled perimeter angle
// has the same cosine and mirrored sine across each coordinate axis.
vec2 contourPhase(vec2 local) {
    vec2 p = abs(local);
    float best = 1e30;
    float fraction = 0.0;
    for (int i = 0; i < 32; ++i) {
        if (i >= u_segments) break;
        vec4 a = u_quarter[i];
        vec4 b = u_quarter[i + 1];
        vec2 segment = b.xy - a.xy;
        float t = clamp(dot(p - a.xy, segment) / max(dot(segment, segment), 1e-6), 0.0, 1.0);
        vec2 offset = p - mix(a.xy, b.xy, t);
        float dist = dot(offset, offset);
        if (dist < best) {
            best = dist;
            fraction = mix(a.z, b.z, t);
        }
    }
    float angle = 4.0 * PI * fraction;
    return vec2(cos(angle), sin(angle) * sign(local.x * local.y));
}

vec2 doublePhase(vec2 v, float denominator) {
  return vec2(v.x * v.x - v.y * v.y, 2.0 * v.x * v.y) / max(denominator, 1e-12);
}

Optics opticsAt(vec2 p) {
    Optics optics = Optics(vec2(0), 0.0, 0.0, 0.0, 1.0, 0.0, 1.0);
    if (all(lessThan(abs(p - u_mouseSpring), u_flatHalfSize))) return optics;

    vec2 p1 = (vec2(0, 0) - u_resolution.xy * 0.5) / u_resolution.y;
    vec2 p2 = (vec2(0, 0) - u_mouseSpring) / u_resolution.y;
    vec2 distances = shapeDistances(p1, p2, p);
    float sdf = smin(distances.x, distances.y, u_mergeRate);
    optics.coverage = 1.0 - smoothstep(-0.001, 0.001, sdf);
    if (sdf >= 0.001) return optics;

    vec2 side = 1.0 - 2.0 * mod(floor(p - u_renderOrigin), 2.0);
    vec2 quad = side * (vec2(distanceAt(p + vec2(side.x, 0)), distanceAt(p + vec2(0, side.y))) - sdf);
    float signedInside = -sdf / (max(length(quad), 0.000001) * u_dpr);
    float inside = max(signedInside, 0.0);
    float softness = 0.5 / u_dpr;
    bool nearRim = abs(signedInside) < 1.0 + softness + 2.0 / u_dpr;
    float depth = -sdf * (u_resolution.y / u_dpr);
    if (depth >= u_refThickness && !nearRim) return optics;

    if (depth < u_refThickness) {
        float ratio = 1.0 - depth / u_refThickness;
        float incident = asin(clamp(ratio * ratio, 0.0, 1.0));
        float transmitted = asin(clamp(sin(incident) / u_refFactor, -1.0, 1.0));
        float bend = -tan(transmitted - incident);
        if (bend > 0.0) {
            float east = distanceAt(p + vec2(1, 0)), west = distanceAt(p - vec2(1, 0));
            float north = distanceAt(p + vec2(0, 1)), south = distanceAt(p - vec2(0, 1));
            vec2 normal = 0.5 * vec2(east - west, north - south) * (1.414213562 * 1000.0);
            optics.magnitude = length(normal);
            optics.shift = -normal * bend * u_refDistance * u_dpr * u_resolution.y;
            float edge = clamp(pow(1.0 - depth / 1500.0 * pow(500.0 / 30.0, 2.0) + 0.2, 5.0), 0.0, 1.0);
            optics.fresnel = edge;
            float angle = optics.magnitude > 0.000001 ? atan(normal.y, normal.x) : 0.0;
            if (angle < 0.0) angle += 2.0 * PI;
            angle = (angle - PI / 4.0 + u_glareAngle) * 2.0;
            bool farSide = (angle > PI * 1.5 && angle < PI * 3.5) || angle < -PI * 0.5;
            float peak = (0.5 + 0.5 * sin(angle)) * (farSide ? 0.96 : 1.2) * u_glareFactor;
            optics.glare = clamp(pow(max(0.0, peak), 1.1), 0.0, 1.0) * edge;
        }
    }

    if (nearRim && inside < 1.0 + softness) {
        vec2 dx = shapeDistances(p1, p2, p + vec2(1, 0)) - shapeDistances(p1, p2, p - vec2(1, 0));
        vec2 dy = shapeDistances(p1, p2, p + vec2(0, 1)) - shapeDistances(p1, p2, p - vec2(0, 1));
        vec2 rimGradient = 0.5 * vec2(dx.y, dy.y);
        vec2 physical = doublePhase(rimGradient, dot(rimGradient, rimGradient));
        vec2 arc = contourPhase((p - u_mouseSpring) / u_dpr);
        vec2 phase = mix(arc, physical, 0.25);
        float signal = dot(phase, vec2(cos(2.0 * u_glareAngle), -sin(2.0 * u_glareAngle)));
        float progress = acos(clamp(signal, -1.0, 1.0)) / PI;
        float fade = max(0.75 * 0.67, u_quarter[0].w / u_dpr);
        float shade = 1.0 - smoothstep(max(0.75 - fade, 0.0), 0.75, progress);
        optics.shade = 1.0 - 0.6 * shade * (1.0 - smoothstep(max(1.0 - softness, 0.0), 1.0 + softness, inside));
    }
    optics.rim = 1.0 - smoothstep(0.0, 1.25, abs(signedInside - 0.65));
    return optics;
}

#endif
#ifndef BUILD_OPTICS
vec4 blurredAt(vec2 uv) {
    return texture2D(u_blurredBg, (uv * u_resolution - u_blurRegion.xy) / u_blurRegion.zw);
}

vec4 shadeOptics(Optics optics) {
    if (optics.coverage <= 0.0) return vec4(0.0);
    vec3 color;
    if (optics.magnitude > 0.0) {
        vec2 offset = optics.shift / u_resolution;
        float dispersion = 0.02 * u_refDispersion;
        vec3 source = vec3(blurredAt(v_uv + offset * (1.0 + dispersion)).r,
                           blurredAt(v_uv + offset).g,
                           blurredAt(v_uv + offset * (1.0 - dispersion)).b);
        vec3 white = SRGB_TO_LCH(vec3(1));
        white.x = clamp(white.x + 4.0 * optics.fresnel, 0.0, 100.0);
        color = mix(source, LCH_TO_SRGB(white), optics.fresnel * u_fresnelFactor * 0.7 * optics.magnitude);
        if (optics.glare > 0.0) {
            vec3 highlight = SRGB_TO_LCH(source);
            highlight.x = clamp(highlight.x + 150.0 * optics.glare, 0.0, 120.0);
            highlight.y += 30.0 * optics.glare;
            color = mix(color, LCH_TO_SRGB(highlight), optics.glare * optics.magnitude);
        }
    } else {
        color = blurredAt(v_uv).rgb;
    }
    color = mix(color * optics.shade, vec3(0.82, 0.90, 0.96), optics.rim * u_rimLight);
    return vec4(color * optics.coverage, optics.coverage);
}

#endif

#if defined(BUILD_OPTICS)
uniform int u_mapPass;

void main() {
    Optics optics = opticsAt(gl_FragCoord.xy);
    if (u_mapPass == 0) {
        // Two signed 12-bit displacements; their scale follows the display density.
        vec2 encoded = clamp(floor(optics.shift * u_shiftPrecision + 2048.5), 0.0, 4095.0);
        vec2 high = floor(encoded / 256.0);
        vec2 low = encoded - high * 256.0;
        gl_FragColor = vec4(low / 255.0, (high.x * 16.0 + high.y) / 255.0, optics.magnitude / u_magnitudeScale);
    } else {
        gl_FragColor = vec4(optics.coverage, optics.fresnel, optics.glare, optics.shade);
    }
}
#elif defined(SAMPLE_OPTICS)
uniform sampler2D u_shiftMap, u_lightMap;
uniform vec2 u_mapSize;

void main() {
    if (all(lessThan(abs(gl_FragCoord.xy - u_mouseSpring), u_flatHalfSize))) {
        gl_FragColor = blurredAt(v_uv);
        return;
    }
    vec2 uv = gl_FragCoord.xy / u_mapSize;
    vec4 light = texture2D(u_lightMap, uv);
    if (light.r <= 0.0) {
        gl_FragColor = vec4(0.0);
        return;
    }
    vec4 encodedShift = texture2D(u_shiftMap, uv);
    vec3 bits = floor(encodedShift.rgb * 255.0 + 0.5);
    float highX = floor(bits.z / 16.0);
    vec2 high = vec2(highX, bits.z - 16.0 * highX);
    vec2 shift = (high * 256.0 + bits.xy - 2048.0) / u_shiftPrecision;
    gl_FragColor = shadeOptics(Optics(shift, encodedShift.a * u_magnitudeScale, light.g, light.b, light.a, 0.0, light.r));
}
#else
void main() {
    gl_FragColor = shadeOptics(opticsAt(gl_FragCoord.xy + u_renderOrigin));
}
#endif
