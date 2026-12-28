#version 300 es
precision mediump float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uFromTex;
uniform sampler2D uToTex;
uniform int uTransitionType;
uniform float uProgress;

void main() {
    float p = clamp(uProgress, 0.0, 1.0);
    float ep = p * p * (3.0 - 2.0 * p);
    vec4 a = texture(uFromTex, vUv);
    vec4 b = texture(uToTex, vUv);
    if (uTransitionType == 1) {
        fragColor = mix(a, b, ep);
    } else if (uTransitionType == 2) {
        fragColor = p < 0.5 ? mix(a, vec4(0.0, 0.0, 0.0, 1.0), p * 2.0) : mix(vec4(0.0, 0.0, 0.0, 1.0), b, (p - 0.5) * 2.0);
    } else if (uTransitionType == 3) {
        fragColor = p < 0.5 ? mix(a, vec4(1.0), p * 2.0) : mix(vec4(1.0), b, (p - 0.5) * 2.0);
    } else if (uTransitionType == 4) {
        fragColor = vUv.x + ep < 1.0 ? texture(uFromTex, vec2(vUv.x + ep, vUv.y)) : texture(uToTex, vec2(vUv.x + ep - 1.0, vUv.y));
    } else if (uTransitionType == 5) {
        fragColor = vUv.x - ep >= 0.0 ? texture(uFromTex, vec2(vUv.x - ep, vUv.y)) : texture(uToTex, vec2(vUv.x - ep + 1.0, vUv.y));
    } else if (uTransitionType == 6) {
        fragColor = vUv.y + ep < 1.0 ? texture(uFromTex, vec2(vUv.x, vUv.y + ep)) : texture(uToTex, vec2(vUv.x, vUv.y + ep - 1.0));
    } else if (uTransitionType == 7) {
        fragColor = vUv.y - ep >= 0.0 ? texture(uFromTex, vec2(vUv.x, vUv.y - ep)) : texture(uToTex, vec2(vUv.x, vUv.y - ep + 1.0));
    } else if (uTransitionType == 8) {
        vec2 zA = clamp((vUv - 0.5) / (1.0 + ep * 0.8) + 0.5, 0.0, 1.0);
        vec2 zB = clamp((vUv - 0.5) / (0.6 + ep * 0.4) + 0.5, 0.0, 1.0);
        fragColor = mix(texture(uFromTex, zA), texture(uToTex, zB), ep);
    } else if (uTransitionType == 9) {
        vec2 zA = clamp((vUv - 0.5) / (1.0 - ep * 0.35) + 0.5, 0.0, 1.0);
        vec2 zB = clamp((vUv - 0.5) / (1.4 - ep * 0.4) + 0.5, 0.0, 1.0);
        fragColor = mix(texture(uFromTex, zA), texture(uToTex, zB), ep);
    } else if (uTransitionType == 10) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.02, ep + 0.02, 1.0 - vUv.x));
    } else if (uTransitionType == 11) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.02, ep + 0.02, vUv.x));
    } else if (uTransitionType == 12) {
        fragColor = mix(a, b, 1.0 - smoothstep(ep - 0.08, ep + 0.08, distance(vUv, vec2(0.5)) * 1.414));
    } else if (uTransitionType == 13) {
        float n = fract(sin(floor(vUv.y * 24.0) * 91.7 + p * 43.1) * 43758.5);
        fragColor = n < p ? b : a;
    } else {
        fragColor = mix(a, b, p);
    }
}
