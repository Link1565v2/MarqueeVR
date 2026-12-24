#version 430
#extension GL_ARB_separate_shader_objects : enable
#extension GL_ARB_shading_language_420pack : enable

#include <data/shaders/common.glsl>
#include <data/shaders/app2vertex.glsl>

layout(std140, set = 3, binding = 0) uniform MaterialUniform {
  vec4 emissiveFactor; // screen centre xyz, screen width
  vec4 albedoFactor;   // screen height, house lights 0-1, part of the frame one eye uses (xy)
} g_MaterialUniform;

layout(set = 3, binding = 1) uniform sampler2D emissive;

// Pixels cost far more than corners, so everything that can be is worked out here.
layout(location = 0) out vec4 vPlace;      // position, and distance to the viewer
layout(location = 1) out vec3 vLight;
layout(location = 2) out vec3 vShine;      // reflections and own glow
layout(location = 3) flat out vec3 vPaint;
layout(location = 4) flat out vec4 vWeave;
layout(location = 5) flat out int vKind;
layout(location = 6) flat out float vGloss;   // above zero: theatre.frag adds the reflections
layout(location = 7) out vec3 vNormal;
layout(location = 8) out vec4 vBaked;

#include <theatreFilm.glsl>
#include <theatreLighting.glsl>

void main() {
  App2VertexUnpacked app = getApp2VertexUnpacked();
  vec4 world = g_PrimitiveUniform.worldFromObject * vec4(app.position, 1.0);
  vec3 normal = normalize((transpose(g_PrimitiveUniform.objectFromWorld) * vec4(app.normal, 0.0)).xyz);

  // Shaders see a right-handed world. Flip z back to match the app's coordinates.
  vec3 position = vec3(world.xy, -world.z);
  normal = vec3(normal.xy, -normal.z);
  vec3 eye = getEyeCenter();
  vec3 toEye = vec3(eye.xy, -eye.z) - position;
  float away = length(toEye);
  toEye /= max(away, 0.001);
  vec4 baked = vec4(app.linearColor, app.alphaMat);
  vec4 screen = g_MaterialUniform.emissiveFactor;
  vec4 params = g_MaterialUniform.albedoFactor;
  normal = seenNormal(normal, toEye, app.uv.x);

  vKind = surfaceKind(app.uv);
  vec4 paint = PALETTE[vKind];
  vPlace = vec4(position, away);
  vPaint = paint.rgb;
  vWeave = weave(vKind);
  vLight = metalLight(paint, roomLight(emissive, position, normal, baked, screen, params));
  vShine = ownGlow(paint, app.uv.y, params);
  vNormal = normal;
  vBaked = baked;
  // On polished surfaces, reflections worked out at the corners would show up as triangles.
  vGloss = paint.a >= 0.7 ? paint.a : 0.0;
  if (vGloss == 0.0) {
    vShine += reflections(
        emissive, position, normal, toEye, paint.a, paint.rgb, baked, screen, params, 0.55, 0.0);
  }

  gl_Position = getClipFromWorld() * world;
  postprocessPosition(gl_Position);
}
