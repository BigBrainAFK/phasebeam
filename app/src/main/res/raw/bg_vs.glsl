// highp is always available in vertex shaders (and the default there). Like the original, only the
// color is lowp: lowp positions would snap the background to a coarse grid on some GPUs.
precision highp float;

attribute vec2 aPosition;
attribute vec3 aColor;

uniform float uXOffset;

varying lowp vec3 vColor;

void main() {
    gl_Position = vec4(aPosition.x + uXOffset / 3.5, aPosition.y, 0.0, 1.0);
    vColor = aColor;
}