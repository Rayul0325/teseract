#version 330 compatibility

out vec2 place;

void main() {
	gl_Position = ftransform();
	place = gl_MultiTexCoord0.xy;
}
