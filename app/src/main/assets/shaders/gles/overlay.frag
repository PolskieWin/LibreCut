#version 300 es
precision highp float;

in vec2 vNormUv;
out vec4 fragColor;

uniform sampler2D uOverlayTex;

void main() {
    fragColor = texture(uOverlayTex, vec2(vNormUv.x, 1.0 - vNormUv.y));
}
