precision highp float;

attribute vec3 aPosition;

uniform float uScaleSize;
uniform float uXOffset;

varying float vAlpha;

void main() {
    vec4 objPos = vec4(aPosition, 1.0);
    float tmpPointSize = aPosition.z * 7.0;

    vAlpha = 0.5 - tmpPointSize / 1000.0;

    objPos.z = 0.0;
    objPos.x = objPos.x - uXOffset * tmpPointSize / 100.0;

    // Like the original, positions are used as they are (-1 .. 1 across the screen on both axes).
    // It did set up a projection matrix, but this shader never used it.
    gl_Position = objPos;
    gl_PointSize = tmpPointSize * uScaleSize;
}