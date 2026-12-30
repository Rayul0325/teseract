#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:projection.glsl>

layout(location = 0) in vec2 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;

layout(location = 0) out vec2 uv;
layout(location = 1) out vec4 tint;

void main() {
    gl_Position = ProjMat * vec4(Position, -5000.0, 1.0);
    uv = UV0;
    tint = Color;
}
