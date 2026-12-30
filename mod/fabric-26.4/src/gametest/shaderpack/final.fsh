#version 330 compatibility

uniform sampler2D colortex0;
uniform sampler2D colortex1;
uniform sampler2D colortex2;
uniform sampler2D colortex3;
uniform sampler2D colortex4;
uniform sampler2D colortex5;
uniform sampler2D colortex6;
uniform sampler2D colortex7;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform sampler2D depthtex2;
in vec2 place;
layout(location = 0) out vec4 color;

// Red and blue change places, so a test can see that the pack is in use. The others are only read, as real packs do: nothing of them is seen.
void main() {
	vec4 others = texture(colortex1, place) + texture(colortex2, place) + texture(colortex3, place) + texture(colortex4, place) + texture(colortex5, place) + texture(colortex6, place) + texture(colortex7, place)
			+ texture(depthtex0, place) + texture(depthtex1, place) + texture(depthtex2, place);
	color = vec4(texture(colortex0, place).bgr + min(abs(others.rgb), 0.0), 1.0);
}
