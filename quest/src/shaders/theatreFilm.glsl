// FilmLight.kt stores the film in three sizes of blur below each other: 5.5, 7 and 8.5.
#define STORED_FILM
vec3 filmPart(sampler2D film, vec2 uv, float part) {
  return textureLod(film, vec2(uv.x, (part + clamp(uv.y, 0.02, 0.98)) / 3.0), 0.0).rgb;
}

vec3 filmColour(sampler2D film, vec2 uv, float blur) {
  float part = clamp((blur - 5.5) / 1.5, 0.0, 2.0);
  float low = floor(part);
  vec3 colour = filmPart(film, uv, low);
  return part == low ? colour : mix(colour, filmPart(film, uv, low + 1.0), part - low);
}
