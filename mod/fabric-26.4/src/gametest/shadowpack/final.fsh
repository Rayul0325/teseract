#version 330 compatibility

const int shadowMapResolution = 1024;
const float shadowDistance = 24.0;

uniform sampler2D shadowtex0;
in vec2 place;
layout(location = 0) out vec4 color;

// Instead of the world, what the sun sees: everything that throws a shadow. The grey begins anew every few blocks, so that one block of height is a clear step.
void main() {
	color = vec4(vec3(fract(texture(shadowtex0, place).r * 64.0)), 1.0);
}
