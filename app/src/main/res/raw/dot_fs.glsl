// highp is optional in GLES2 fragment shaders (compile fails on GPUs without it, e.g. Mali-400),
// mediump is what the original RenderScript version used and is plenty for a texture lookup
precision mediump float;

uniform sampler2D uTexture;

varying float vAlpha;
varying vec2 vTexCoord;

void main()  {
    vec4 texColor = texture2D(uTexture, vTexCoord);
    texColor.a = vAlpha;

    gl_FragColor = texColor;
}