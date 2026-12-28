#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
in vec2 vNormUv;
out vec4 fragColor;

uniform samplerExternalOES uTexture;
uniform sampler2D uMatteTex;
uniform float uUseMatte;
uniform mat4 uTexMatrix;
uniform float uViewportAspect;

uniform vec4 uGrade0;    // brightness, contrast, saturation, exposure
uniform vec4 uGrade1;    // sharpen, highlights, shadows, temperature
uniform vec4 uGrade2;    // tint, vignette, grain, fade
uniform vec4 uEffect;    // type, intensity, timeSec, opacity
uniform vec4 uMask0;     // shape, centerX, centerY, sizeX
uniform vec4 uMask1;     // sizeY, rotationRad, feather, invert
uniform vec4 uChroma;    // enabled, similarity, smoothness, spill
uniform vec4 uKeyRgb;    // r, g, b, blendMode
uniform vec2 uLutParams; // lutIndex, lutIntensity

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

float hash21(vec2 uv) {
    uv = fract(uv * vec2(123.34, 456.21));
    uv += dot(uv, uv + 45.32);
    return fract(uv.x * uv.y);
}

vec2 toTexUv(vec2 normUv) {
    vec2 safe = clamp(normUv, vec2(0.001), vec2(0.999));
    return (uTexMatrix * vec4(safe, 0.0, 1.0)).xy;
}

vec3 sCurve(vec3 x, float amt) {
    vec3 s = x * x * (3.0 - 2.0 * x);
    return mix(x, s, amt);
}

vec3 applyBuiltinLut(vec3 c, int id, float intensity) {
    if (id <= 0 || intensity <= 0.001) return c;
    float y = luma(c);
    vec3 o = c;
    if (id == 1) {
        o = sCurve(vec3(c.r * 1.05 + 0.015, c.g * 1.01, c.b * 0.90), 0.35);
    } else if (id == 2) {
        float sh = 1.0 - y;
        o = sCurve(vec3(c.r + y * 0.08 - sh * 0.06, c.g + sh * 0.02, c.b + sh * 0.11 - y * 0.08), 0.45);
    } else if (id == 3) {
        o = sCurve(mix(vec3(y), c, 0.82) + vec3(-0.02, 0.01, 0.06), 0.25);
    } else if (id == 4) {
        o = sCurve(vec3(c.r * 1.07 + 0.02, c.g * 1.03 + 0.01, c.b * 0.88 + 0.02), 0.30);
    } else if (id == 5) {
        o = vec3(0.07) + c * vec3(0.88, 0.87, 0.89);
    } else if (id == 6) {
        o = vec3(sCurve(vec3(y), 0.55));
    } else if (id == 7) {
        o = vec3(sCurve(vec3(y), 0.90));
    } else if (id == 8) {
        o = sCurve(mix(vec3(y), c, 0.45), 0.75);
    } else if (id == 9) {
        o = vec3(c.r * 1.12 + 0.03, c.g * 1.02 + 0.01, c.b * 0.82);
    } else if (id == 10) {
        o = sCurve(vec3(c.r * 1.04 + (1.0 - y) * 0.05, c.g * 0.92, c.b * 1.10 + y * 0.04), 0.45);
    } else if (id == 11) {
        o = vec3(0.05, 0.05, 0.06) + mix(vec3(y), c, 0.78) * 0.93;
    } else if (id == 12) {
        o = sCurve(mix(vec3(y), c, 1.28), 0.35);
    }
    return mix(c, clamp(o, 0.0, 1.0), clamp(intensity, 0.0, 1.0));
}

vec3 applyGrading(vec3 c, vec2 normUv) {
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
    c = applyBuiltinLut(c, int(uLutParams.x + 0.5), uLutParams.y);
    c = mix(c, c * 0.85 + vec3(0.09), clamp(uGrade2.w, 0.0, 1.0));
    float d = distance(normUv, vec2(0.5));
    c *= 1.0 - smoothstep(0.35, 0.82, d) * clamp(uGrade2.y, 0.0, 1.0) * 0.75;
    float tWrap = mod(uEffect.z, 17.0);
    c += vec3((hash21(normUv * 320.0 + tWrap) - 0.5) * uGrade2.z * 0.12);
    return clamp(c, 0.0, 1.0);
}

float computeMask(vec2 normUv) {
    int shape = int(uMask0.x + 0.5);
    if (shape == 0) return 1.0;
    float aspect = max(uViewportAspect, 0.25);
    vec2 rel = normUv - uMask0.yz;
    rel.x *= aspect;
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
    vec2 normUv = clamp(vNormUv, 0.001, 0.999);
    int eff = int(uEffect.x + 0.5);
    float inten = clamp(uEffect.y, 0.0, 1.0);
    float t = mod(uEffect.z, 60.0);

    // Apply all spatial effects in display-oriented normUv BEFORE uTexMatrix transform
    vec2 sampleNorm = normUv;
    if (eff == 5 && inten > 0.001) {
        sampleNorm += vec2(sin(t * 45.0), cos(t * 39.0)) * 0.018 * inten;
    } else if (eff == 6 && inten > 0.001) {
        float z = 1.0 + sin(t * 8.0) * 0.08 * inten;
        sampleNorm = (sampleNorm - 0.5) / z + 0.5;
    } else if (eff == 1 && inten > 0.001) {
        float bar = floor(normUv.y * 28.0);
        sampleNorm.x = fract(sampleNorm.x + (hash21(vec2(bar, floor(t * 18.0))) - 0.5) * 0.08 * inten);
    }

    vec4 src = texture(uTexture, toTexUv(sampleNorm));
    vec3 col = src.rgb;
    float alpha = src.a * uEffect.w;

    // Chroma key BEFORE color grading so LUTs/exposure do not corrupt key matching
    if (uChroma.x > 0.5) {
        float dist = distance(col, uKeyRgb.rgb);
        float ckA = smoothstep(uChroma.y, uChroma.y + max(uChroma.z, 0.005), dist);
        col = mix(col, vec3(luma(col)), (1.0 - ckA) * uChroma.w);
        alpha *= ckA;
    }

    // AI Person Cutout alpha matte
    if (uUseMatte > 0.5) {
        float matte = texture(uMatteTex, vec2(normUv.x, 1.0 - normUv.y)).r;
        alpha *= smoothstep(0.18, 0.82, matte);
    }

    // Unsharp-mask sharpen in normUv space
    if (abs(uGrade1.x) > 0.01) {
        vec2 px = vec2(0.002, 0.002);
        vec3 blur = (
            texture(uTexture, toTexUv(sampleNorm + vec2(px.x, 0.0))).rgb +
            texture(uTexture, toTexUv(sampleNorm - vec2(px.x, 0.0))).rgb +
            texture(uTexture, toTexUv(sampleNorm + vec2(0.0, px.y))).rgb +
            texture(uTexture, toTexUv(sampleNorm - vec2(0.0, px.y))).rgb
        ) * 0.25;
        col = col + (col - blur) * (uGrade1.x * 1.4);
    }

    if ((eff == 2 || eff == 4) && inten > 0.001) {
        float dx = 0.012 * inten;
        col.r = texture(uTexture, toTexUv(sampleNorm + vec2(dx, 0.0))).r;
        col.b = texture(uTexture, toTexUv(sampleNorm - vec2(dx, 0.0))).b;
        if (eff == 4) col *= 0.92 + 0.08 * sin(normUv.y * 420.0);
    } else if (eff == 3 && inten > 0.001) {
        float stepUv = 0.004 * inten;
        vec3 acc = vec3(0.0);
        for (int oy = -1; oy <= 1; oy++) {
            for (int ox = -1; ox <= 1; ox++) {
                acc += texture(uTexture, toTexUv(sampleNorm + vec2(float(ox), float(oy)) * stepUv)).rgb;
            }
        }
        col = acc / 9.0;
    } else if (eff == 7 && inten > 0.001) {
        col = mix(col, vec3(luma(col)), inten);
    } else if (eff == 8 && inten > 0.001) {
        vec3 sep = vec3(
            dot(col, vec3(0.393, 0.769, 0.189)),
            dot(col, vec3(0.349, 0.686, 0.168)),
            dot(col, vec3(0.272, 0.534, 0.131))
        );
        col = mix(col, sep, inten);
    } else if (eff == 9 && inten > 0.001) {
        vec3 r = texture(uTexture, toTexUv(sampleNorm + vec2(0.002, 0.0))).rgb;
        vec3 d = texture(uTexture, toTexUv(sampleNorm + vec2(0.0, 0.002))).rgb;
        col = mix(col, vec3((length(r - col) + length(d - col)) * 2.5), inten);
    } else if (eff == 10 && inten > 0.001) {
        float hi = smoothstep(0.65, 1.0, luma(col));
        col += vec3(hi * 0.32 * inten, hi * 0.09 * inten, 0.0);
    }

    col = applyGrading(col, normUv);
    alpha *= computeMask(normUv);
    fragColor = vec4(clamp(col, 0.0, 1.0), clamp(alpha, 0.0, 1.0));
}
