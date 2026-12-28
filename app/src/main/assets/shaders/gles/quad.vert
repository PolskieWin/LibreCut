#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTexMatrix;
uniform mat4 uMvpMatrix;
out vec2 vUv;
out vec2 vNormUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPos, 0.0, 1.0);
    vNormUv = aTexCoord;
    vUv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
