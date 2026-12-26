// Shared by the Quest and PC versions.

// Same order as the Surface enum in Mesh.kt. The last number is gloss: how strongly the surface
// mirrors the screen. Above 1 it is a metal, which tints its reflections.
const int SURFACES = 49;
const vec4 PALETTE[SURFACES] = vec4[SURFACES](
    vec4(0.060, 0.030, 0.034, 0.00), // Carpet
    vec4(0.060, 0.046, 0.050, 0.00), // Wall
    vec4(0.110, 0.046, 0.050, 0.00), // WallPanel
    vec4(0.080, 0.070, 0.066, 0.00), // Ceiling
    vec4(0.200, 0.022, 0.028, 0.05), // Seat
    vec4(0.032, 0.028, 0.027, 0.25), // SeatFrame
    vec4(0.260, 0.018, 0.024, 0.04), // Curtain
    vec4(0.014, 0.014, 0.015, 0.00), // Mask
    vec4(1.000, 0.560, 0.230, 0.00), // WarmLight
    vec4(0.075, 0.070, 0.066, 0.00), // Ground
    vec4(0.720, 0.430, 0.130, 1.55), // Gold
    vec4(0.330, 0.270, 0.200, 0.03), // Plaster
    vec4(0.150, 0.070, 0.032, 0.30), // Wood
    vec4(0.085, 0.034, 0.018, 0.45), // Leather
    vec4(0.420, 0.260, 1.000, 0.00), // VioletLight
    vec4(0.520, 0.520, 0.540, 1.70), // Metal
    vec4(0.330, 0.014, 0.014, 0.85), // PaintRed
    vec4(0.030, 0.110, 0.180, 0.85), // PaintBlue
    vec4(0.480, 0.430, 0.330, 0.75), // PaintCream
    vec4(0.012, 0.015, 0.018, 1.00), // Glass
    vec4(0.018, 0.018, 0.019, 0.12), // Rubber
    vec4(0.026, 0.048, 0.016, 0.00), // Grass
    vec4(0.022, 0.060, 0.020, 0.08), // Leaf
    vec4(1.000, 0.050, 0.030, 0.00), // RedLight
    vec4(0.050, 0.900, 0.250, 0.00), // GreenLight
    vec4(0.110, 0.016, 0.022, 0.00), // PalaceCarpet
    vec4(0.750, 0.620, 0.340, 0.00), // Popcorn
    vec4(0.200, 0.200, 0.205, 0.00), // Canvas
    vec4(0.042, 0.016, 0.230, 1.00), // PaintPurple
    vec4(0.800, 0.800, 0.780, 0.05), // PlateWhite
    vec4(0.260, 0.270, 0.285, 1.00), // Headlight
    vec4(0.017, 0.034, 0.092, 0.05), // SeatBlue
    vec4(0.034, 0.036, 0.042, 0.00), // Acoustic
    vec4(0.120, 0.420, 1.000, 0.00), // BlueLight
    vec4(0.360, 0.028, 0.018, 0.50), // Tomato
    vec4(0.042, 0.042, 0.045, 0.30), // Trim
    vec4(0.070, 0.070, 0.074, 0.00), // Suede
    vec4(0.006, 0.006, 0.007, 0.95), // GlossBlack
    vec4(0.150, 0.088, 0.048, 0.06), // Deck
    vec4(0.120, 0.050, 0.036, 0.00), // Brick
    vec4(0.125, 0.122, 0.118, 0.02), // Concrete
    vec4(0.300, 0.265, 0.210, 0.02), // Linen
    vec4(0.022, 0.110, 0.115, 0.03), // Teal
    vec4(0.300, 0.085, 0.030, 0.03), // Rust
    vec4(0.200, 0.203, 0.215, 0.00), // Flannel
    vec4(0.250, 0.140, 0.066, 0.14), // Oak
    vec4(0.330, 0.300, 0.250, 0.00), // Rug
    vec4(0.400, 0.365, 0.310, 0.00), // Paint
    vec4(0.170, 0.260, 0.520, 0.00)  // Dusk
);

#ifndef STORED_FILM
// The film, blurred. Every step of blur is twice as wide, and 0 is sharp.
vec3 filmColour(sampler2D film, vec2 uv, float blur) { return textureLod(film, uv, blur).rgb; }
#endif

#ifndef STORED_GRAIN
float hash(vec3 p) {
  p = fract(p * vec3(0.1031, 0.1030, 0.0973));
  p += dot(p, p.yxz + 33.33);
  return fract((p.x + p.y) * p.z);
}

float noise(vec3 p) {
  vec3 cell = floor(p);
  vec3 f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  return mix(
      mix(mix(hash(cell), hash(cell + vec3(1, 0, 0)), f.x),
          mix(hash(cell + vec3(0, 1, 0)), hash(cell + vec3(1, 1, 0)), f.x), f.y),
      mix(mix(hash(cell + vec3(0, 0, 1)), hash(cell + vec3(1, 0, 1)), f.x),
          mix(hash(cell + vec3(0, 1, 1)), hash(cell + vec3(1, 1, 1)), f.x), f.y), f.z);
}
#endif

// Thin sheets are seen from both sides, so their normal turns with the viewer. It does that
// gradually: turning at once would make whole triangles flash when the viewer moves a little.
// Solid shapes, marked by a whole surface number, are never seen from the inside.
vec3 seenNormal(vec3 normal, vec3 toEye, float surface) {
  if (fract(surface + 0.125) < 0.25) return normal;
  return normal * clamp((dot(normal, toEye) + 0.15) * 10.0, -1.0, 1.0);
}

int surfaceKind(vec2 surface) { return clamp(int(surface.x + 0.5), 0, SURFACES - 1); }

// How fine and how strong the weave, grain or pile of a surface is. The same for a whole triangle,
// so it isn't worked out per pixel.
vec4 weave(int kind) {
  if (kind == 0 || kind == 25) return vec4(vec3(140.0), 0.55);
  if (kind == 2 || kind == 4 || kind == 6 || kind == 31 || kind == 32) return vec4(260.0, 190.0, 260.0, 0.16);
  if (kind == 12) return vec4(26.0, 2.2, 26.0, 0.6);
  if (kind == 13 || kind == 35) return vec4(vec3(75.0), 0.16);
  if (kind == 36) return vec4(vec3(300.0), 0.22);
  if (kind == 9) return vec4(vec3(38.0), 0.7);
  if (kind == 22) return vec4(vec3(16.0), 0.7);
  if (kind == 21) return vec4(70.0, 20.0, 34.0, 0.75);
  if (kind == 38) return vec4(30.0, 30.0, 2.6, 0.45);
  if (kind == 39 || kind == 40) return vec4(vec3(34.0), kind == 39 ? 0.4 : 0.2);
  if (kind > 40 && kind < 45) return vec4(260.0, 190.0, 260.0, 0.16);
  if (kind == 45) return vec4(22.0, 48.0, 2.4, 0.22);
  if (kind == 46) return vec4(vec3(140.0), 0.3);
  return vec4(0.0);
}

// A dark line this far from its middle, half as wide as wide. Where a pixel covers more than the line
// it turns fainter instead of thinner, so it stays steady as the head moves.
float seam(float off, float wide, float away) {
  float soft = 0.002 + away * 0.0011;
  return (1.0 - smoothstep(max(wide - soft, 0.0), wide + soft, off)) * wide / (wide + soft);
}

// Fades out with distance, before it could shimmer.
vec3 material(int kind, vec4 weave, vec3 albedo, vec3 p, float away) {
  if (weave.w == 0.0) return albedo;
  vec3 scale = weave.xyz;
  if (kind == 21 && away < 40.0) {
    // Broad patches of longer and shorter grass, with fine blades up close.
    p = vec3(p.x * 0.8 + p.z * 0.6, p.y, p.z * 0.8 - p.x * 0.6);
    float patches = 0.65 + 0.7 * noise(p * 0.45 + 40.0) * (0.6 + 0.8 * noise(p * 3.1 + 40.0));
    albedo *= mix(patches, 1.0, smoothstep(20.0, 40.0, away));
  }
  if (kind == 25) {
    // Gold medallions woven into the carpet.
    vec2 tile = fract(p.xz * 1.1) - 0.5;
    float r = length(tile) + 0.035 * cos(8.0 * atan(tile.y, tile.x + 0.0001));
    float ring = 1.0 - smoothstep(0.015, 0.035, abs(r - 0.3));
    ring += 1.0 - smoothstep(0.08, 0.11, r);
    albedo = mix(albedo, vec3(0.30, 0.16, 0.05), 0.7 * ring * (1.0 - smoothstep(5.0, 14.0, away)));
  }
  if (kind == 38 && away < 16.0) {
    // Boards, each a slightly different brown.
    float across = p.x / 0.145;
    float board = floor(across);
    float off = (0.5 - abs(across - board - 0.5)) * 0.145;
    float tone = 0.75 + 0.5 * noise(vec3(board * 7.0, 0.0, 3.5));
    albedo *= mix(tone * (1.0 - 0.8 * seam(off, 0.006, away)), 0.94, smoothstep(7.0, 16.0, away));
  }
  if (kind == 39 && away < 26.0) {
    // Bricks, every other course moved by half of one.
    float course = p.y / 0.115;
    float row = floor(course);
    float along = (p.x + p.z) / 0.32 + 0.5 * mod(row, 2.0);
    float brick = floor(along);
    float off = min((0.5 - abs(course - row - 0.5)) * 0.115, (0.5 - abs(along - brick - 0.5)) * 0.32);
    float tone = 0.7 + 0.6 * noise(vec3(brick * 5.0, 0.0, row * 11.0));
    albedo *= mix(tone * (1.0 - 0.6 * seam(off, 0.008, away)), 0.93, smoothstep(9.0, 26.0, away));
  }
  float fade = weave.w * (1.0 - smoothstep(0.25, 0.9, away * max(scale.x, scale.z) * 0.0016));
  if (fade < 0.01) return albedo;
  return albedo * (1.0 + fade * (noise(p * scale) - 0.5) * 2.0);
}

// Light from the house lamps. baked: house light and openness from the mesh colours.
vec3 lampLight(vec4 baked, vec4 params) {
  return baked.rgb * 3.0 * mix(0.012, 1.0, params.y) + vec3(0.010, 0.010, 0.013) * baked.a;
}

// All the light that reaches a surface. It changes slowly across the room, so the Quest works it
// out per vertex and the PC per pixel.
// screen: centre and width. params: screen height, house lights 0-1, part of the film one eye sees.
vec3 roomLight(
    sampler2D film, vec3 position, vec3 normal, vec4 baked, vec4 screen, vec4 params) {
  vec2 size = vec2(screen.w, params.x);
  // The film lights the room through six soft patches.
  vec3 light = vec3(0.0);
  vec3 average = vec3(0.0);
  vec2 patchSize = size / vec2(3.0, 2.0);
  float area = patchSize.x * patchSize.y;
  for (int i = 0; i < 6; i++) {
    vec2 cell = (vec2(i % 3, i / 3) + 0.5) / vec2(3.0, 2.0);
    vec3 source = screen.xyz + vec3((cell - 0.5) * size, 0.0);
    vec3 toSource = source - position;
    float squared = max(dot(toSource, toSource), 0.01);
    vec3 direction = toSource / sqrt(squared);
    float facing = max(dot(normal, direction) * 0.9 + 0.1, 0.0) * max(direction.z, 0.0);
    vec2 uv = vec2(cell.x, 1.0 - cell.y) * params.zw;
    vec3 patchColour = filmColour(film, uv, 7.0);
    average += patchColour / 6.0;
    light += patchColour * facing * area / (3.1416 * squared + area);
  }
  // Light that has bounced around the room arrives from everywhere.
  float spread = length(position - screen.xyz) / size.x;
  light = light * 6.5 + average * 0.30 / (1.0 + spread * spread);

  // Right beside the picture, its glow takes the colour of the nearest part of its edge.
  vec2 nearest = clamp(position.xy, screen.xy - size * 0.5, screen.xy + size * 0.5);
  vec3 beside = position - vec3(nearest, screen.z);
  float apart = dot(beside, beside);
  if (apart < 0.64 * size.y * size.y) {
    float gap = sqrt(apart) / size.y;
    vec2 at = (nearest - screen.xy) / size + 0.5;
    vec2 uv = clamp(vec2(at.x, 1.0 - at.y), 0.04, 0.96) * params.zw;
    float glow = 1.0 / (1.0 + 90.0 * gap * gap) * (1.0 - smoothstep(0.3, 0.8, gap));
    light += filmColour(film, uv, 5.5 + min(gap * 12.0, 2.5)) * glow * 2.6;
  }
  return light * baked.a + lampLight(baked, params) * 1.5;
}

// Reflections of the screen and the lamps.
// toEye: direction to the viewer. tint: own colour, which metals give to their reflections.
// soft: least blur. Between corners that are far apart, sharp reflections would become triangles.
// bend: how far the normal turns within a pixel. Thin rounded trim mirrors a wide sweep of the room in
// each pixel. Showing one direction of it would make the trim glitter as the head moves.
vec3 reflections(
    sampler2D film, vec3 position, vec3 normal, vec3 toEye, float gloss, vec3 tint, vec4 baked,
    vec4 screen, vec4 params, float soft, float bend) {
  if (gloss <= 0.0) return vec3(0.0);
  bool metal = gloss > 1.0;
  if (metal) gloss -= 1.0;
  vec2 size = vec2(screen.w, params.x);
  float slant = 1.0 - clamp(dot(normal, toEye), 0.0, 1.0);
  float grazing = slant * slant * slant * slant * slant;
  tint = metal ? tint * 1.3 : vec3(0.05 + 0.75 * grazing);
  vec3 ray = reflect(-toEye, normal);
  // Lamps show up as a soft sheen.
  vec3 result = lampLight(baked, params) * (0.5 + 0.5 * ray.y) * (metal ? 1.6 : 0.9);
  // Follow the reflection to the screen. Rougher and further means blurrier.
  if (ray.z > 0.02) {
    float travel = (screen.z - position.z) / ray.z;
    vec2 hit = (position.xy + ray.xy * travel - screen.xy) / size + 0.5;
    float blur = clamp((1.02 - gloss) * travel / size.x, soft, 0.6);
    // A ray that skims along the screen crosses it quickly as it turns, hence the second ray.z.
    vec2 sweep = min(4.0 * bend * abs(travel) / (size * ray.z), vec2(20.0));
    vec2 wide = sqrt(blur * blur + sweep * sweep);
    // The wider the blur, the dimmer: the light is spread out, not added to.
    vec2 edge = smoothstep(-wide, wide, hit) - smoothstep(-wide, wide, hit - 1.0);
    float seen = edge.x * edge.y * step(0.0, travel);
    if (seen > 0.0) {
      vec2 uv = clamp(vec2(hit.x, 1.0 - hit.y), 0.01, 0.99) * params.zw;
      result += filmColour(film, uv, clamp(9.0 + log2(max(wide.x, wide.y)), 2.0, 8.0)) * seen * baked.a;
    }
  }
  // Corners that face away only show at the rim, where a full reflection would flash.
  return tint * gloss * result * smoothstep(-0.3, 0.05, dot(normal, toEye));
}

// Metals show less of their own colour.
vec3 metalLight(vec4 paint, vec3 light) { return light * (paint.a > 1.0 ? 0.45 : 1.0); }

// lamp: how strongly the surface glows by itself.
vec3 ownGlow(vec4 paint, float lamp, vec4 params) {
  return paint.rgb * lamp * mix(0.10, 1.6, params.y);
}

vec3 exposed(vec3 colour) { return vec3(1.0) - exp(-colour * 1.4); }
