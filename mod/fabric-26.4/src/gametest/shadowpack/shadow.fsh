#version 330 compatibility

uniform sampler2D gtexture;
in vec2 place;
layout(location = 0) out vec4 color;

void main() {
	color = texture(gtexture, place);
	if (color.a < 0.1) discard;
}
