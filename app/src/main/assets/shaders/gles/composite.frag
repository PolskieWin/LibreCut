#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTexture;
uniform vec4 uGrade0; // brightness, contrast, saturation, exposure
uniform vec4 uGrade1; // sharpen, highlights, shadows, temperature
uniform vec4 uGrade2; // tint, vignette, grain, fade
uniform vec4 uEffect; // type, intensity, timeSec, opacity
uniform vec4 uMask0;  // shape, centerX, centerY, sizeX
uniform vec4 uMask1;  // sizeY, rotationRad, feather, invert
uniform vec4 uChroma; // enabled, similarity, smoothness, spill
uniform vec4 uKeyRgb; // r, g, b, blendMode

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

float hash21(vec2 uv) {
    uv = fract(uv * vec2(123.34, 456.21));
    uv += dot(uv, uv + 45.32);
    return fract(uv.x * uv.y);
}

vec3 applyGrading(vec3 c, vec2 uv) {
    c *= exp2(uGrade0.w * 1.5);
    c += uGrade0.x * 0.5;
    c = (c - 0.5) * (1.0 + uGrade0.y) + 0.5;
    float y = luma(c);
    c += smoothstep(0.5, 1.0, y) * uGrade1.y * 0.35;
    c += (1.0 - smoothstep(0.0, 0.5, y)) * uGrade1.z * 0.35;
    c.r += uGrade1.w * 0.12;
    c.b -= uGrade1.w * 0.12;
    c.g += uGrade2.x * 0.10;
    float lum = luma(c);
    c = mix(vec3(lum), c, 1.0 + uGrade0.z);
    c = mix(c, c * 0.85 + vec3(0.09), clamp(uGrade2.w, 0.0, 1.0));
    float d = distance(uv, vec2(0.5));
    c *= 1.0 - smoothstep(0.35, 0.82, d) * clamp(uGrade2.y, 0.0, 1.0) * 0.75;
    c += vec3((hash21(uv * 512.0 + uEffect.z) - 0.5) * uGrade2.z * 0.12);
    return clamp(c, 0.0, 1.0);
}

float computeMask(vec2 uv) {
    int shape = int(uMask0.x + 0.5);
    if (shape == 0) return 1.0;
    vec2 rel = uv - uMask0.yz;
    float cs = cos(-uMask1.y);
    float sn = sin(-uMask1.y);
    rel = vec2(rel.x * cs - rel.y * sn, rel.x * sn + rel.y * cs);
    float f = max(uMask1.z, 0.002);
    float m = 1.0;
    if (shape == 1) {
        m = smoothstep(-f, f, rel.y);
    } else if (shape == 2) {
        vec2 n = rel / max(vec2(uMask0.w, uMask1.x), vec2(0.01));
        m = 1.0 - smoothstep(1.0 - f, 1.0 + f, length(n));
    } else if (shape == 3) {
        vec2 d = abs(rel) - max(vec2(uMask0.w, uMask1.x), vec2(0.01));
        m = 1.0 - smoothstep(-f, f, max(d.x, d.y));
    } else if (shape == 4) {
        m = 1.0 - smoothstep(-f, f, abs(rel.y) - max(uMask1.x * 0.5, 0.01));
    }
    return uMask1.w > 0.5 ? (1.0 - m) : m;
}

void main() {
    vec2 uv = clamp(vUv, 0.0, 1.0);
    int eff = int(uEffect.x + 0.5);
    float inten = clamp(uEffect.y, 0.0, 1.0);
    float t = uEffect.z;

    if (eff == 5) {
        uv += vec2(sin(t * 45.0), cos(t * 39.0)) * 0.018 * inten;
    } else if (eff == 6) {
        float z = 1.0 + sin(t * 8.0) * 0.08 * inten;
        uv = (uv - 0.5) / z + 0.5;
    } else if (eff == 1) {
        float bar = floor(uv.y * 28.0);
        uv.x = fract(uv.x + (hash21(vec2(bar, floor(t * 18.0))) - 0.5) * 0.08 * inten);
    }

    vec4 src = texture(uTexture, clamp(uv, 0.0, 1.0));
    vec3 col = src.rgb;

    if (eff == 2 || eff == 4) {
        float dx = 0.012 * inten;
        col.r = texture(uTexture, clamp(uv + vec2(dx, 0.0), 0.0, 1.0)).r;
        col.b = texture(uTexture, clamp(uv - vec2(dx, 0.0), 0.0, 1.0)).b;
        if (eff == 4) col *= 0.92 + 0.08 * sin(uv.y * 420.0);
    } else if (eff == 3) {
        float stepUv = 0.004 * inten;
        vec3 acc = vec3(0.0);
        for (int oy = -1; oy <= 1; oy++) {
            for (int ox = -1; ox <= 1; ox++) {
                acc += texture(uTexture, clamp(uv + vec2(float(ox), float(oy)) * stepUv, 0.0, 1.0)).rgb;
            }
        }
        col = acc / 9.0;
    } else if (eff == 7) {
        col = mix(col, vec3(luma(col)), inten);
    } else if (eff == 8) {
        vec3 sep = vec3(
            dot(col, vec3(0.393, 0.769, 0.189)),
            dot(col, vec3(0.349, 0.686, 0.168)),
            dot(col, vec3(0.272, 0.534, 0.131))
        );
        col = mix(col, sep, inten);
    } else if (eff == 9) {
        vec3 r = texture(uTexture, clamp(uv + vec2(0.002, 0.0), 0.0, 1.0)).rgb;
        vec3 d = texture(uTexture, clamp(uv + vec2(0.0, 0.002), 0.0, 1.0)).rgb;
        col = mix(col, vec3((length(r - col) + length(d - col)) * 2.5), inten);
    } else if (eff == 10) {
        float hi = smoothstep(0.65, 1.0, luma(col));
        col += vec3(hi * 0.32 * inten, hi * 0.09 * inten, 0.0);
    }

    col = applyGrading(col, uv);
    float alpha = src.a * uEffect.w * computeMask(vUv);
    if (uChroma.x > 0.5) {
        float dist = distance(col, uKeyRgb.rgb);
        float ckA = smoothstep(uChroma.y, uChroma.y + max(uChroma.z, 0.005), dist);
        col = mix(col, vec3(luma(col)), (1.0 - ckA) * uChroma.w);
        alpha *= ckA;
    }
    fragColor = vec4(clamp(col, 0.0, 1.0), clamp(alpha, 0.0, 1.0));
}
