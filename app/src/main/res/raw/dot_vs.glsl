precision highp float;

attribute vec3 aPosition;
// Which corner of the particle's square this vertex is, -1 or +1 on both axes
attribute vec2 aCorner;

uniform float uScaleSize;
uniform float uXOffset;
// Size of one pixel in clip space: 2 / viewport width, 2 / viewport height
uniform vec2 uPixelSize;

varying float vAlpha;
varying vec2 vTexCoord;

void main() {
    vec4 objPos = vec4(aPosition, 1.0);
    float tmpPointSize = aPosition.z * 7.0;

    vAlpha = 0.5 - tmpPointSize / 1000.0;

    objPos.z = 0.0;
    objPos.x = objPos.x - uXOffset * tmpPointSize / 100.0;

    // The original drew point sprites tmpPointSize * uScaleSize pixels wide. This draws the same
    // square as two triangles: many phone GPUs drop a point sprite as a whole as soon as its center
    // leaves the screen, so big dots vanished at the edges while half of them was still visible.
    objPos.xy += aCorner * (tmpPointSize * uScaleSize * 0.5) * uPixelSize;

    // Like the original, positions are used as they are (-1 .. 1 across the screen on both axes).
    // It did set up a projection matrix, but this shader never used it.
    gl_Position = objPos;

    // Same orientation as gl_PointCoord, which starts in the upper left corner
    vTexCoord = vec2(aCorner.x + 1.0, 1.0 - aCorner.y) * 0.5;
}