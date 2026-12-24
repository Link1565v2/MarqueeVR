#version 430
#extension GL_ARB_separate_shader_objects : enable
#extension GL_ARB_shading_language_420pack : enable

// Adds the fine texture of each surface, and the reflections in polished ones, to the light from
// theatre.vert.

#include <data/shaders/common.glsl>

layout(std140, set = 3, binding = 0) uniform MaterialUniform {
  vec4 emissiveFactor; // screen centre xyz, screen width
  vec4 albedoFactor;   // screen height, house lights 0-1, part of the frame one eye uses (xy)
} g_MaterialUniform;

layout(set = 3, binding = 1) uniform sampler2D emissive;

layout(set = 3, binding = 2) uniform sampler2D grain;

layout(location = 0) in vec4 vPlace;
layout(location = 1) in vec3 vLight;
layout(location = 2) in vec3 vShine;
layout(location = 3) flat in vec3 vPaint;
layout(location = 4) flat in vec4 vWeave;
layout(location = 5) flat in int vKind;
layout(location = 6) flat in float vGloss;
layout(location = 7) in vec3 vNormal;
layout(location = 8) in vec4 vBaked;

layout(location = 0) out vec4 outColor;

// Looking random values up is much quicker than working them out. One texel is one step of noise.
#define STORED_GRAIN
float noise(vec3 p) {
  vec2 at = vec2(p.x + 0.73 * p.y, p.z + 0.41 * p.y) / 256.0;
  return textureLod(grain, fract(at), 0.0).r;
}

#include <theatreFilm.glsl>
#include <theatreLighting.glsl>

void main() {
  vec3 albedo = material(vKind, vWeave, vPaint, vPlace.xyz, vPlace.w);
  vec3 shine = vShine;
  if (vGloss > 0.0) {
    vec3 eye = getEyeCenter();
    vec3 toEye = normalize(vec3(eye.xy, -eye.z) - vPlace.xyz);
    vec3 normal = normalize(vNormal);
    float bend = max(length(dFdx(normal)), length(dFdy(normal)));
    shine += reflections(
        emissive, vPlace.xyz, normal, toEye, vGloss, vPaint, vBaked,
        g_MaterialUniform.emissiveFactor, g_MaterialUniform.albedoFactor, 0.12, bend);
  }
  outColor = vec4(exposed(albedo * vLight + shine), 1.0);
}
