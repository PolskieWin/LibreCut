#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vNormUv;
out vec4 fragColor;

uniform samplerExternalOES uFromTex;
uniform samplerExternalOES uToTex;
uniform mat4 uFromMatrix;
uniform mat4 uToMatrix;
uniform int uTransitionType;
uniform float uProgress;

vec4 sampleFrom(vec2 uv) {
    vec2 safe = clamp(uv, 0.001, 0.999);
    return texture(uFromTex, (uFromMatrix * vec4(safe, 0.0, 1.0)).xy);
}

vec4 sampleTo(vec2 uv) {
    vec2 safe = clamp(uv, 0.001, 0.999);
    return texture(uToTex, (uToMatrix * vec4(safe, 0.0, 1.0)).xy);
}

void main() {
    float p = clamp(uProgress, 0.0, 1.0);
    float ep = p * p * (3.0 - 2.0 * p);
    vec2 uv = clamp(vNormUv, 0.001, 0.999);
    vec4 a = sampleFrom(uv);
    vec4 b = sampleTo(uv);

    if (uTransitionType == 1) {
        fragColor = mix(a, b, ep);
    } else if (uTransitionType == 2) {
        fragColor = p < 0.5 ? mix(a, vec4(0.0, 0.0, 0.0, 1.0), p * 2.0) : mix(vec4(0.0, 0.0, 0.0, 1.0), b, (p - 0.5) * 2.0);
    } else if (uTransitionType == 3) {
        fragColor = p < 0.5 ? mix(a, vec4(1.0), p * 2.0) : mix(vec4(1.0), b, (p - 0.5) * 2.0);
    } else if (uTransitionType == 4) {
        fragColor = uv.x + ep < 1.0 ? sampleFrom(vec2(uv.x + ep, uv.y)) : sampleTo(vec2(uv.x + ep - 1.0, uv.y));
    } else if (uTransitionType == 5) {
        fragColor = uv.x - ep >= 0.0 ? sampleFrom(vec2(uv.x - ep, uv.y)) : sampleTo(vec2(uv.x - ep + 1.0, uv.y));
    } else if (uTransitionType == 6) {
        fragColor = uv.y + ep < 1.0 ? sampleFrom(vec2(uv.x, uv.y + ep)) : sampleTo(vec2(uv.x, uv.y + ep - 1.0));
    } else if (uTransitionType == 7) {
        fragColor = uv.y - ep >= 0.0 ? sampleFrom(vec2(uv.x, uv.y - ep)) : sampleTo(vec2(uv.x, uv.y - ep + 1.0));
    } else if (uTransitionType == 8) {
        vec2 zA = (uv - 0.5) / (1.0 + ep * 0.8) + 0.5;
        vec2 zB = (uv - 0.5) / (0.6 + ep * 0.4) + 0.5;
        fragColor = mix(sampleFrom(zA), sampleTo(zB), ep);
    } else if (uTransitionType == 9) {
        vec2 zA = (uv - 0.5) / (1.0 - ep * 0.35) + 0.5;
        vec2 zB = (uv - 0.5) / (1.4 - ep * 0.4) + 0.5;
        fragColor = mix(sampleFrom(zA), sampleTo(zB), ep);
    } else if (uTransitionType == 10) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.02, ep + 0.02, 1.0 - uv.x));
    } else if (uTransitionType == 11) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.02, ep + 0.02, uv.x));
    } else if (uTransitionType == 12) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.08, ep + 0.08, distance(uv, vec2(0.5)) * 1.414));
    } else if (uTransitionType == 13) {
        float n = fract(sin(floor(uv.y * 24.0) * 91.7 + p * 43.1) * 43758.5);
        fragColor = n < p ? b : a;
    } else {
        fragColor = mix(a, b, p);
    }
}
