#version 110

uniform sampler2D DiffuseSampler;
uniform float Strength;
uniform float SourceWidth;
uniform float Demo;

varying vec2 texCoord;

void main() {
    vec4 color = texture2D(DiffuseSampler, texCoord);
    float centerX = floor(SourceWidth * 0.5);
    float stepSize = Demo > 0.5 && gl_FragCoord.x < centerX ? 0.0 : Strength;
    float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    // Strength is one source step at most. Quantize once for the 8-bit display or screenshot.
    vec3 rgb = clamp(color.rgb + (noise - 0.5) * stepSize, 0.0, 1.0);
    rgb = floor(rgb * 255.0 + 0.5) / 255.0;
    if (Demo > 0.5 && gl_FragCoord.x >= centerX && gl_FragCoord.x < centerX + 1.0) {
        rgb = vec3(1.0) - rgb;
    }
    gl_FragColor = vec4(rgb, color.a);
}
