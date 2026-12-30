#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;

layout(location = 0) in vec2 uv;
layout(location = 1) in vec4 tint;

layout(location = 0) out vec4 fragColor;

void main() {
#ifdef PICTURE
    // A picture of the game. Its alpha channel holds leftovers, so only the colour is used.
    fragColor = vec4(texture(Sampler0, uv).rgb, 1.0) * tint;
#elif defined(SPRITE)
    // From the sheet of the blocks, with holes where one sees through.
    fragColor = texture(Sampler0, uv) * tint;
#else
    // The font sheet has one channel: how much of the pixel the shape covers.
    fragColor = vec4(tint.rgb, tint.a * texture(Sampler0, uv).r);
#endif
}
