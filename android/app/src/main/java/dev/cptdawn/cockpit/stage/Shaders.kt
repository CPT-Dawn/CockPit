package dev.cptdawn.cockpit.stage

// The stage's shaders, GLSL ES 3.00. Every position is in design pixels, 1280 x 800, y downward.
// A shader that glows runs twice a frame: once small into the bloom (u_pass 1), once onto the screen (u_pass 0).

private const val HEAD = """#version 300 es
precision highp float;
precision highp int;
const float TAU = 6.2831853;
"""

/** The load ramp of the instruments (see loadColor): mint at rest, cyan when busy, through gold to amber, red near full. */
private const val RAMP = """
vec3 ramp(float f) {
  const vec3 mint = vec3(.30, .96, .71), cyan = vec3(.35, .84, 1.), gold = vec3(1., .89, .60), amber = vec3(1., .72, .42), crit = vec3(1., .36, .48);
  if (f < .55) return mix(mint, cyan, f / .55);
  if (f < .72) return mix(cyan, gold, (f - .55) / .17);
  if (f < .85) return mix(gold, amber, (f - .72) / .13);
  return mix(amber, crit, min((f - .85) / .12, 1.));
}
"""

/** Each core's load, four to a vector, going round the star from twelve o'clock. */
private const val CORES = """
uniform vec4 u_core[16];
uniform float u_n;
float core(highp float i) { highp int k = int(mod(i, u_n)); return u_core[k >> 2][k & 3]; }
/** The load at a turn, blended from each core to the next. */
float around(highp float turn) {
  highp float s = turn * u_n - .5, i = floor(s);
  return mix(core(i), core(i + 1.), smoothstep(0., 1., s - i));
}
"""

internal const val SCREEN_VERTEX = HEAD + """
layout(location = 0) in vec2 a_at;
out vec2 v;
void main() { v = a_at; gl_Position = vec4(a_at.x * 2. - 1., 1. - a_at.y * 2., 0., 1.); }
"""

/** Drawing into a texture and reading it back keep y the same way up only when the write is flipped. */
internal const val TARGET_VERTEX = HEAD + """
layout(location = 0) in vec2 a_at;
out vec2 v;
void main() { v = a_at; gl_Position = vec4(a_at * 2. - 1., 0., 1.); }
"""

internal const val BODY_VERTEX = HEAD + """
layout(location = 0) in vec2 a_at;
uniform vec4 u_rect;
uniform float u_flip;
out vec2 p;
void main() {
  p = (a_at - .5) * u_rect.zw;
  vec2 at = u_rect.xy + p;
  gl_Position = vec4(at.x / 640. - 1., (1. - at.y / 400.) * u_flip, 0., 1.);
}
"""

/**
 * The nebula, drawn small and stretched: clouds of teal and violet folded through each other, the
 * star's corona reaching out through them, and a warm band low in the sky at dawn and dusk. The
 * gas bends the clouds by its drift (u_drift); its light is laid on them later (see [BLEND]). On Standby the
 * star gives way to the dawn and the Milky Way. It keeps the square root of each colour, so the darks
 * keep their steps.
 */
internal const val NEBULA = HEAD + "precision mediump float;\n" + RAMP + CORES + """
in highp vec2 v;
uniform sampler2D u_noise;
uniform highp sampler2D u_drift;
uniform highp float u_t;
uniform float u_energy, u_gpu, u_warm, u_alert, u_standby, u_power;
uniform highp vec2 u_star;
uniform highp vec3 u_sun, u_pole, u_heart, u_looks;
out vec4 o;
void main() {
  highp vec2 px = v * vec2(1280., 800.);
  // The clouds are read from where the gas dragged them here from, so they swirl as it does.
  highp vec2 p = (px + texture(u_drift, v).rg) / 800.;
  highp vec2 q = texture(u_noise, p * .33 + vec2(u_t * .0023, -u_t * .0015)).rg - .5;
  float cloud = texture(u_noise, p * .52 + q * .42 + vec2(-u_t * .0019, u_t * .0012)).r;
  float veil = texture(u_noise, p * .95 + q * .75 + vec2(u_t * .0016, u_t * .0007)).b;
  float mass = texture(u_noise, p * .24 - q * .30 + .31).g;
  cloud = smoothstep(.36, .82, cloud);
  veil = veil * veil;
  float right = smoothstep(.35, 1.05, v.x), left = 1. - smoothstep(.0, .6, v.x);
  vec3 col = vec3(.010, .019, .036);
  col += vec3(.012, .115, .120) * cloud * (.45 + .8 * mass);
  col += vec3(.110, .060, .235) * smoothstep(.30, .85, mass + .32 * right - .12) * (.30 + .9 * veil) * (.75 + .6 * u_gpu);
  col += vec3(.016, .095, .165) * left * veil * 1.25;
  col += vec3(.10, .34, .30) * veil * veil * cloud * .75;
  float rise0 = smoothstep(-60., 10., u_sun.z);
  if (u_standby < .5) {
    col *= 1.3;
    highp vec2 d = px - u_star;
    highp float r = length(d), turn = fract(atan(d.x, -d.y) / TAU);
    float load = around(turn);
    float ray = texture(u_noise, vec2(turn * 2., r * .0016 - u_t * .010)).r * texture(u_noise, vec2(turn * 5. + .2, r * .0024 - u_t * .022)).b;
    vec3 star = mix(ramp(u_energy), ramp(load), .4);
    col += star * (exp(-r / 62.) * .22 + exp(-r / (110. + 150. * load)) * ray * (.30 + .45 * load)) * (.60 + .30 * u_energy) * u_power;
    // The console below lies in the shade.
    col *= mix(1., .50, smoothstep(330., 460., px.y));
    float low = exp(-abs(px.y - 352.) / 70.);
    col += vec3(.42, .17, .13) * low * u_warm * (.22 + .5 * cloud);
  } else {
    highp vec2 d = (px - u_sun.xy) / vec2(1.7, 1.);
    highp float r = length(d);
    float rise = smoothstep(-90., 12., u_sun.z);
    col *= .55;
    // The Milky Way where it lies tonight: each pixel's direction, and how far that is from the galaxy's plane.
    highp vec2 s = vec2(px.x - u_looks.x, u_looks.y - px.y) / u_looks.z;
    highp float ss = dot(s, s);
    highp vec3 way = vec3(2. * s, 1. - ss) / (1. + ss);
    highp float off = dot(way, u_pole);
    float bright = .55 + .45 * dot(way, u_heart);
    float lane = texture(u_noise, p * .9 + q * .3 + .17).g;
    float dust = texture(u_noise, p * 2.3 + .4).b;
    float band = exp(-off * off * 26.) * .55 + exp(-pow(off + (lane - .5) * .16, 2.) * 190.) * .8;
    band *= 1. - .72 * smoothstep(.46, .70, lane) * exp(-off * off * 60.);
    col += mix(vec3(.10, .13, .22), vec3(.27, .22, .20), bright * band) * band * (.40 + .9 * dust * dust) * (.45 + .75 * bright) * (1. - .6 * rise0);
    col += (vec3(.95, .46, .22) * exp(-r / 85.) * .55 + vec3(.62, .20, .34) * exp(-r / 190.) * .34 + vec3(.16, .16, .46) * exp(-r / 380.) * .30) * rise;
  }
  float edge = max(max(1. - px.x / 150., (px.x - 1130.) / 150.), max(1. - px.y / 120., (px.y - 680.) / 120.));
  col += vec3(1., .22, .32) * u_alert * pow(clamp(edge, 0., 1.), 2.2);
  vec2 c = v - .5;
  col *= 1. - .62 * dot(c, c);
  o = vec4(sqrt(max(col, 0.)), 1.);
}
"""

/** One step down the bloom's ladder: half the size, each pixel five taps of the one above. */
internal const val BLOOM_DOWN = HEAD + """
precision mediump float;
in highp vec2 v;
uniform sampler2D u_from;
uniform highp vec2 u_texel;
out vec4 o;
void main() {
  vec3 c = texture(u_from, v).rgb * 4.;
  c += texture(u_from, v + u_texel).rgb + texture(u_from, v - u_texel).rgb;
  c += texture(u_from, v + vec2(u_texel.x, -u_texel.y)).rgb + texture(u_from, v - vec2(u_texel.x, -u_texel.y)).rgb;
  o = vec4(c * .125, 1.);
}
"""

/** One step back up: the wide blur from below, softened, over this step's own. */
internal const val BLOOM_UP = HEAD + """
precision mediump float;
in highp vec2 v;
uniform sampler2D u_from, u_own;
uniform highp vec2 u_texel;
uniform float u_wide, u_keep;
out vec4 o;
void main() {
  vec3 c = texture(u_from, v + vec2(u_texel.x, 0.) * 2.).rgb + texture(u_from, v - vec2(u_texel.x, 0.) * 2.).rgb;
  c += texture(u_from, v + vec2(0., u_texel.y) * 2.).rgb + texture(u_from, v - vec2(0., u_texel.y) * 2.).rgb;
  c += 2. * (texture(u_from, v + u_texel).rgb + texture(u_from, v - u_texel).rgb);
  c += 2. * (texture(u_from, v + vec2(u_texel.x, -u_texel.y)).rgb + texture(u_from, v - vec2(u_texel.x, -u_texel.y)).rgb);
  o = vec4(c / 12. * u_wide + texture(u_own, v).rgb * u_keep, 1.);
}
"""

/** How many squares the sky is cut into to bend it, across and down. */
internal const val BENT_WIDE = 64
internal const val BENT_HIGH = 40

/**
 * The sky as the drums bend it, for every pass that shows it, so its layers stay together. The bend is
 * smooth, so it is worked out at the corners of [BENT_WIDE] by [BENT_HIGH] squares and not at each pixel.
 * Drawn as that many strips, one a row, with no attributes.
 */
private const val BENT = """
/** How fast the gas goes at the corners of the squares, in design pixels a second. */
uniform highp sampler2D u_speed;
/** How old the nebula and the gas's light are that this pass shows, in seconds. */
uniform vec2 u_since;
uniform vec2 u_star;
uniform float u_thump;
/** The fronts the drums sent out: where from, how far out, and how far they shift the sky, in design pixels. */
uniform vec4 u_front[3];
/** The place on the target, where on the nebula and on the gas's light it looks, all from 0 to 1, and how far it lies from the star. */
out vec2 v, v_sky, v_gas, v_off;
/** What a front lifts at a place r from its middle: a crest with a trough before and behind it. */
vec2 lifted(vec4 front, vec2 px) {
  vec2 d = px - front.xy;
  float r = length(d) + 1., w = (r - front.z) * .019;
  return d / r * front.w * w * exp(-w * w);
}
void main() {
  v = vec2(gl_VertexID >> 1, gl_InstanceID + (gl_VertexID & 1)) / vec2($BENT_WIDE., $BENT_HIGH.);
  vec2 px = v * vec2(1280., 800.);
  v_off = px - u_star;
  // The drums bend the whole sky: the fronts as they pass, and round the star the cone's own swing.
  vec2 bend = lifted(u_front[0], px) + lifted(u_front[1], px) + lifted(u_front[2], px);
  bend -= v_off * u_thump * exp(-length(v_off) * .0052) * .011;
  // Both are a little old and are moved on along the gas's speed, so they glide from frame to frame however seldom they are made anew.
  vec2 goes = texelFetch(u_speed, ivec2(gl_VertexID >> 1, gl_InstanceID + (gl_VertexID & 1)), 0).rg;
  // What is very fast turns before it gets there.
  goes /= 1. + length(goes) * .0012;
  v_sky = (px + bend - goes * u_since.x) / vec2(1280., 800.);
  v_gas = (px + bend - goes * u_since.y) / vec2(1280., 800.);
"""

internal const val BENT_VERTEX = HEAD + BENT + "  gl_Position = vec4(v * 2. - 1., 0., 1.);\n}\n"

/** [BENT_VERTEX] on the screen, whose rows go up. */
internal const val BENT_SCREEN_VERTEX = HEAD + BENT + "  gl_Position = vec4(v.x * 2. - 1., 1. - v.y * 2., 0., 1.);\n}\n"

/** The glass's thick edge shows what lies further in, as a lens does: how far off, from what its shade holds. */
private const val LENS = "const vec2 LENS = vec2(.050, .080);\n"

/** What makes the colours of a light the gas carries differ, drawn out: dyes that mix go grey. thick is all three together. */
private const val DYES = """
vec3 dyes(vec3 ink, float thick) { return max(ink * 1.75 - thick * .25, 0.); }
/** How much a dye shows of the clouds behind it, so a deep one is never flat. */
float clouds(vec3 sky) { return .55 + min(5. * (sky.r + sky.g + sky.b), 1.6); }
/** How much of it is let show, r pixels from the star: the star's own dial stays clear of it, and it keeps further off words than the clouds do, so the shade counts twice for it. */
float shown(float r, vec4 shade) { return smoothstep(96., 215., r) * shade.r * (1.6 - .5 * shade.g); }
/** Where, from 0 to 1 down the screen, the finely drawn light goes over into the one drawn small. */
uniform highp vec2 u_fade;
/** How much of the light at y is drawn small. */
float coarse(highp float y) { return clamp((y - u_fade.x) / (u_fade.y - u_fade.x), 0., 1.); }
"""

/**
 * The colour of the light the gas carries over the windshield. All of it that is smooth is worked out here, small; how thick
 * the light lies and how it folds goes on top for each pixel of the screen (see [OPEN_GROUND]), since its threads are what the
 * eye follows. In the alpha how bright the thickest light is there, a sixth of it; like the nebula it keeps the square root of each colour.
 */
internal const val DYE = HEAD + LENS + """
precision mediump float;
""" + DYES + """
in highp vec2 v, v_sky, v_gas, v_off;
uniform sampler2D u_nebula, u_shade, u_ink;
uniform highp vec2 u_shift;
out vec4 o;
void main() {
  vec4 shade = texture(u_shade, v - u_shift);
  highp vec2 lens = (shade.ba - .502) * LENS;
  vec3 ink = texture(u_ink, v_gas - lens).rgb;
  float thick = ink.r + ink.g + ink.b;
  vec3 hue = dyes(ink, thick) / (thick + .004);
  hue *= .27 + .73 * hue;
  float most = max(hue.r, max(hue.g, hue.b));
  vec3 sky = texture(u_nebula, v_sky - lens).rgb;
  o = vec4(sqrt(min(hue / (most + .004) * shown(length(v_off), shade) * shade.r * (1. - coarse(v.y)), 1.)), min(most * clouds(sky * sky) * (1. / 6.), 1.));
}
"""

/**
 * What lies under the glass, drawn small: the nebula dimmed by the glass and its shadow, the bloom
 * of everything that glows (u_glow its wide blur, u_near its own light), and in the alpha how much of the star's light the glass's edges catch
 * there, with the front that crosses the screen as the view lights up. u_shade holds the
 * dimming, the glass's cover and which way its edge bends the nebula. Like the nebula it keeps the square root of each colour.
 */
internal const val BLEND = HEAD + LENS + """
precision mediump float;
""" + DYES + """
in highp vec2 v, v_sky, v_gas, v_off;
uniform sampler2D u_nebula, u_glow, u_shade, u_near, u_ink;
uniform highp vec2 u_shift;
uniform vec3 u_light;
uniform highp float u_wave;
out vec4 o;
void main() {
  vec4 shade = texture(u_shade, v - u_shift);
  highp float r = length(v_off);
  highp vec2 lens = (shade.ba - .502) * LENS;
  vec3 sky = texture(u_nebula, v_sky - lens).rgb;
  sky *= sky;
  // Where the gas is lit it covers the sky behind it. Its light over the windshield is a layer of its own
  // (see [DYE]); below, glass or the planet leaves little of its threads to see, so it is laid on here.
  vec3 ink = texture(u_ink, v_gas - lens).rgb;
  float thick = ink.r + ink.g + ink.b;
  float cloud = clouds(sky);
  sky *= 1. - .6 * min(thick, 1.);
  float rest = coarse(v.y);
  if (rest > 0.) {
    ink = dyes(ink, thick);
    ink *= (.16 + ink * 1.1) * cloud;
    sky += ink * rest * shown(r, shade) / (1. + .95 * max(ink.r, max(ink.g, ink.b)));
  }
  float lit = 1. / (1. + r * r * .0000062);
  float wave = exp(-abs(r - u_wave) * .022) * step(r, u_wave + 40.);
  vec3 col = sky * shade.r + u_light * (lit * shade.g * .030 + wave * .05);
  col += texture(u_glow, v).rgb * .85 + texture(u_near, v).rgb * .30;
  o = vec4(sqrt(min(col, 1.)), min((lit * .62 + wave * .9) * .6, 1.));
}
"""

/**
 * The screen's ground, one pass over every pixel, so it does the least it can: what lies under the
 * glass, stretched, and over it u_map, the glass itself, its colour with a grain that hides banding
 * and in the alpha how well each pixel catches the star's light. [WAKING] is the same while the
 * light's front still runs, with no glass past it yet.
 */
internal const val GROUND = HEAD + """
precision mediump float;
in highp vec2 v;
uniform sampler2D u_under, u_map;
uniform highp vec2 u_shift;
uniform vec3 u_light;
out vec4 o;
void main() {
  vec4 under = texture(u_under, v);
  vec4 map = texture(u_map, v - u_shift);
  o = vec4(under.rgb * under.rgb + map.rgb - .00784 + u_light * (map.a * under.a), 1.);
}
"""

/** The ground of the windshield: [GROUND] with the gas's light, a layer of its own, over it. */
internal const val OPEN_GROUND = HEAD + """
precision mediump float;
in highp vec2 v, v_gas;
uniform sampler2D u_under, u_map, u_dye, u_folds;
uniform highp vec2 u_shift;
uniform vec3 u_light;
out vec4 o;
void main() {
  vec4 under = texture(u_under, v);
  vec4 map = texture(u_map, v - u_shift);
  // How bright the gas's light looks here, up to 6, and what the tint makes of it: bright, but it keeps its colour.
  vec4 dye = texture(u_dye, v);
  float fold = texture(u_folds, vec2(v_gas.x, v_gas.y * 2.)).r;
  float light = fold * fold * dye.a * 36.;
  light /= 1. + .95 * light;
  o = vec4(under.rgb * under.rgb + dye.rgb * dye.rgb * light + map.rgb - .00784 + u_light * (map.a * under.a), 1.);
}
"""

internal const val WAKING = HEAD + """
in vec2 v, v_gas;
uniform sampler2D u_under, u_map, u_dye, u_folds;
uniform vec2 u_shift, u_star;
uniform vec3 u_light;
uniform float u_wave;
out vec4 o;
void main() {
  vec4 under = texture(u_under, v);
  vec4 map = texture(u_map, v - u_shift);
  float there = smoothstep(0., 60., u_wave - length(v * vec2(1280., 800.) - u_star));
  vec4 dye = texture(u_dye, v);
  float fold = texture(u_folds, vec2(v_gas.x, v_gas.y * 2.)).r;
  float light = fold * fold * dye.a * 36.;
  light /= 1. + .95 * light;
  // The tint reaches down to the sill, and nothing past it.
  o = vec4(under.rgb * under.rgb + dye.rgb * dye.rgb * light + (map.rgb - .00784 + u_light * (map.a * under.a)) * there, 1.);
}
"""

/**
 * The corona, drawn at half size since it is all softness: a white-hot rim at the moon's limb,
 * broad streamers that drift and fold, and fine filaments through them, longest over the busy cores.
 * Its light cools from the load's colour to violet as it leaves.
 */
internal const val CORONA = HEAD + "precision mediump float;\n" + RAMP + CORES + """
in highp vec2 v;
uniform sampler2D u_noise;
uniform highp float u_t, u_disc, u_outer, u_wide;
uniform float u_load, u_power, u_breath;
uniform highp vec2 u_ring;
out vec4 o;
void main() {
  highp vec2 p = (v - .5) * u_wide;
  highp float r = length(p);
  highp float turn = fract(atan(p.x, -p.y) / TAU);
  float near = around(turn);
  highp float h = max(r - u_disc, 0.);
  float broad = textureLod(u_noise, vec2(turn + u_t * .0011, h * .0007 - u_t * .0042), 0.).r;
  float fold = textureLod(u_noise, vec2(turn * 3. - u_t * .0017, h * .0021 - u_t * .013), 0.).b;
  float thread = textureLod(u_noise, vec2(turn * 8. + broad * .22, h * .0042 - u_t * .031), 0.).r;
  float reach = 12. + 58. * broad * broad + 52. * near + 10. * u_load;
  float streams = exp(-h / reach) * (.16 + 1.5 * fold * (.35 + thread)) * smoothstep(.12, .75, broad + .5 * near);
  float threads = exp(-h / (reach * 1.35)) * thread * thread * thread * fold * 2.6;
  // The whole star has one temper, and each core tints its own stretch of it.
  vec3 hot = mix(ramp(u_load), ramp(near), .42);
  vec3 cool = mix(hot, vec3(.42, .36, 1.), smoothstep(14., 82., h) * .62);
  vec3 col = cool * (streams * (.62 + .55 * near) + threads * (.40 + .7 * near));
  // The busier, the brighter, but never so bright that its colour burns out and hides the petals.
  col *= 1.6 / (1. + 3.1 * max(col.r, max(col.g, col.b)));
  col += mix(vec3(.74, 1., .93), hot, .30) * exp(-h / 4.2) * (.62 + .30 * u_load + .35 * thread) * u_breath;
  col += hot * exp(-h / 15.) * (.20 + .12 * u_load) * u_breath;
  // A drum's ring runs out along the threads: u_ring is how hard it hit and how far it has come.
  col += cool * u_ring.x * exp(-abs(h - u_ring.y) * .10) * (.04 + .62 * thread * fold);
  o = vec4(col * u_power * smoothstep(min(u_outer + 26., u_wide * .5 - 2.), u_outer - 30., r) * step(u_disc - 3., r), 1.);
}
"""

/** The eclipse's dial, drawn once: the bezel's ticks, the load's ring unlit, and a groove for each core. */
internal const val DIAL = HEAD + """
in vec2 v;
uniform float u_disc, u_outer, u_n, u_wide;
out vec4 o;
void main() {
  vec2 p = (v - .5) * u_wide;
  float r = length(p);
  float turn = fract(atan(p.x, -p.y) / TAU);
  float ring = u_outer - 9., r0 = u_disc + 12., r1 = ring - 9.;
  float w = min(3.1, .27 * TAU * r0 / u_n);
  float across = (fract(turn * u_n) - .5) * TAU * r / u_n;
  float groove = 1. - smoothstep(-.6, .6, length(vec2(across, r - clamp(r, r0, r1))) - w);
  float tick = abs(fract(turn * 72. + .5) - .5) / 72. * TAU * r;
  float major = step(abs(fract(turn * 12. + .5) - .5), .5 / 72. * 12. * .9);
  float a = groove * .075 + (1. - smoothstep(.3, 1.1, abs(r - ring))) * .16;
  a += (1. - smoothstep(.3, 1.1, tick)) * step(u_outer - 4. - 2. * major, r) * step(r, u_outer) * (.16 + .30 * major);
  o = vec4(vec3(.60, .66, .74) * a, 1.);
}
"""

/** The corona and the dial, laid on the sky as light. */
internal const val ECLIPSE = HEAD + """
precision mediump float;
in highp vec2 p;
uniform sampler2D u_corona, u_dial;
uniform highp float u_wide;
uniform float u_light, u_dialled;
out vec4 o;
void main() {
  highp vec2 at = p / u_wide + .5;
  o = vec4(texture(u_corona, at).rgb * u_light + texture(u_dial, at).rgb * u_dialled, 0.);
}
"""

/** The moon that covers the star: dark, so the readout stands on it, its face in faint earthshine, the temperature lit along its limb over 270 degrees. */
internal const val MOON = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform float u_t, u_load, u_temp, u_disc, u_power, u_pass;
uniform vec3 u_heat;
out vec4 o;
void main() {
  float r = length(p), R = u_disc;
  float disc = 1. - smoothstep(R - .8, R + .4, r);
  vec2 q = p / R;
  float z = sqrt(max(1. - dot(q, q), 0.));
  float face = texture(u_noise, q * .22 / (.55 + .45 * z) + vec2(u_t * .0008, .4)).r;
  vec3 dark = vec3(.008, .014, .026) + vec3(.026, .050, .066) * face * face * z + vec3(.05, .16, .15) * pow(1. - z, 3.) * (.3 + u_load);
  vec3 col = dark * (1. - u_pass) * disc;
  float span = fract(atan(p.x, -p.y) / TAU - .625) / .75;
  float limb = 1. - smoothstep(.7, 2.1, abs(r - R + 1.));
  float hot = step(span, u_temp * u_power);
  col += (u_heat * hot * (1.05 + .4 * span) + vec3(.40, .52, .58) * (1. - hot) * .22) * limb;
  o = vec4(col, disc);
}
"""

/** The GPU, a ringed giant lit by the star on its left: its bands stream faster and storms light up as it works. */
internal const val GIANT = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform float u_R, u_spin, u_load, u_star, u_pass, u_power;
out vec4 o;
void main() {
  float r = length(p);
  vec2 q = p / u_R;
  float rr = dot(q, q);
  float ca = cos(-.36), sa = sin(-.36);
  vec3 col = vec3(0.);
  float alpha = 0.;

  // The rings, behind the world and faint before it.
  vec2 e = vec2(q.x * ca - q.y * sa, (q.x * sa + q.y * ca) / .24);
  float er = length(e);
  float dust = texture(u_noise, vec2(er * .9, .13)).r * texture(u_noise, vec2(er * 3.1, atan(e.y, e.x) / TAU + u_spin)).g;
  float ring = smoothstep(1.24, 1.30, er) * (1. - smoothstep(1.66, 1.74, er)) * (1. - .85 * exp(-pow((er - 1.50) * 34., 2.)));
  float before = step(0., e.y);
  vec3 rings = mix(vec3(.42, .34, .86), vec3(.62, .84, 1.), smoothstep(1.3, 1.7, er)) * ring * (.10 + 2.1 * dust) * (.42 + .22 * u_star + .25 * u_load);

  if (rr < 1.04) {
    float z = sqrt(max(1. - rr, 0.));
    vec2 m = vec2(q.x * ca - q.y * sa, q.x * sa + q.y * ca);
    float lon = atan(m.x, z + .001) / TAU + u_spin, lat = asin(clamp(m.y, -1., 1.)) / 3.1416;
    float w = texture(u_noise, vec2(lon, lat * 1.3)).r;
    float storm = texture(u_noise, vec2(lon * 2. + w * .2, lat * 2.4 + .4)).b;
    float band = .5 + .5 * sin(lat * 25. + (w - .5) * 9.);
    vec3 cloud = mix(vec3(.11, .07, .27), vec3(.50, .40, .92), band * .65 + storm * .35);
    vec3 n = vec3(q, z), light = normalize(vec3(-.88, -.22, .42));
    float day = max(dot(n, light), 0.);
    vec3 world = cloud * (.10 + day * day * (.55 + .55 * u_star)) + vec3(.70, .52, 1.) * storm * storm * storm * u_load * .9;
    // The words stand in the middle, so the clouds go dark behind them.
    world *= mix(.36, 1., smoothstep(.10, .85, rr));
    float fresnel = pow(1. - z, 3.);
    world += vec3(.60, .52, 1.) * fresnel * (.10 + 1.25 * max(dot(q, light.xy), 0.) * (.7 + .6 * u_star));
    float disc = 1. - smoothstep(u_R - .8, u_R + .5, r);
    rings *= 1. - disc * (1. - before * .10);
    col = mix(col, world * mix(1., .55, u_pass), disc);
    alpha = disc;
  }
  col += rings * u_power;
  o = vec4(col * u_power, alpha * u_power);
}
"""

/**
 * Memory, an ocean in a glass world: its level is the share in use, and its surface is the [Sea]'s,
 * a height for each of its columns, four to a vector. It foams where the surface is steep or high.
 */
internal const val OCEAN = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform vec4 u_sea[12];
uniform float u_R, u_t, u_level, u_star, u_pass, u_power;
uniform vec3 u_tint;
out vec4 o;
float column(int i) { return u_sea[i >> 2][i & 3]; }
/** The surface at a place counted in strides of so many columns: its height, and its slope a stride. A curve led by three heights, so no corner shows; past the last whole stride its curve runs on to the glass. */
vec2 surface(float s, int stride, float last) {
  float i = clamp(floor(s + .5), 1., last), f = s - i;
  int k = int(i) * stride;
  float a = column(k - stride), b = column(k), c = column(k + stride);
  float rise = .5 * (c - a), bend = a - 2. * b + c;
  return vec2(b + .125 * bend + f * (rise + .5 * f * bend), rise + f * bend);
}
void main() {
  float r = length(p);
  vec2 q = p / u_R;
  float rr = dot(q, q);
  vec3 col = vec3(0.);
  float alpha = 0.;
  if (rr < 1.04) {
    float z = sqrt(max(1. - rr, 0.));
    float at = 1. - 2. * u_level;
    // A column is a twenty-fourth of the radius wide. The back is the same water, mirrored and read at every second column, so it is softer.
    vec2 near = surface(q.x * 24. + 23.5, 1, 46.), far = surface(11.5 - q.x * 11., 2, 22.);
    float slope = near.y * 24.;
    // Measured across the slope and not straight down, so a steep crest's line is as thin as a flat one's.
    float down = q.y - at + near.x, under = down * inversesqrt(1. + slope * slope);
    float aa = 1.3 / u_R;
    float inFront = smoothstep(-aa, aa, under), inBack = smoothstep(-aa, aa, q.y - at + .035 + far.x * .8);
    float deep = clamp(down / 1.4, 0., 1.);
    float foam = clamp(abs(slope) * .55 + near.x * 3. - .22, 0., 1.);
    // The light in the water is bent by the surface it came through, the most close under it.
    vec2 lit = q + vec2(slope * .12, near.x * .7) * (1. - deep) * (1. - deep);
    float caustic = texture(u_noise, lit * vec2(.42, .55) / (.5 + .5 * z) + vec2(u_t * .006, -u_t * .012)).b;
    caustic *= texture(u_noise, lit * vec2(.60, .42) - vec2(u_t * .009, u_t * .004) + .4).b;
    vec3 glassed = vec3(.014, .026, .042) + vec3(.03, .06, .08) * pow(1. - z, 2.);
    vec3 sea = u_tint * (mix(.40, .10, deep) + caustic * mix(.95, .30, deep));
    vec3 crest = mix(u_tint, vec3(1.), .45);
    vec3 world = mix(glassed, u_tint * .17, inBack * .8);
    world = mix(world, sea * mix(.62, 1., smoothstep(.05, .8, rr)), inFront);
    // The foam hangs under the surface, deeper the more there is, and the caustics tear holes in it.
    world += crest * foam * inFront * (1. - smoothstep(0., .03 + .17 * foam, under)) * (.20 + 1.8 * caustic);
    world += crest * (1. - smoothstep(aa, aa * (2.6 + 1.6 * foam), abs(under))) * .85;
    vec3 light = normalize(vec3(.88, -.22, .42));
    float fresnel = pow(1. - z, 3.);
    world += mix(vec3(.55, .85, .95), u_tint, .4) * fresnel * (.13 + 1.15 * max(dot(q, light.xy), 0.) * (.65 + .6 * u_star));
    // The words stand in the middle, so the light falls off behind them.
    vec2 words = vec2(q.x * q.x / .40, (q.y - .10) * (q.y - .10) / .36);
    world *= 1. - .80 * exp(-dot(words, words));
    // The star's reflection, a streak curved along the glass.
    vec2 g = q - vec2(.80, -.36);
    world += vec3(.8, 1., .97) * exp(-pow(rr - .80, 2.) * 260. - dot(g, g) * 9.) * .42;
    float disc = 1. - smoothstep(u_R - .8, u_R + .5, r);
    col = world * disc * mix(1., .5, u_pass);
    alpha = disc;
  }
  o = vec4(col * u_power, alpha * u_power);
}
"""

/** The song's own world, in its album's colours: its bands, storms and rings follow from the song's seed. */
internal const val WORLD = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform float u_R, u_spin, u_seed, u_lit, u_moon, u_pass, u_grow;
uniform vec3 u_a, u_b, u_c;
out vec4 o;
void main() {
  float R = u_R * u_grow;
  float r = length(p);
  vec2 q = p / max(R, 1.);
  float rr = dot(q, q);
  float tilt = -.7 + fract(u_seed * 7.13) * 1.4, ca = cos(tilt), sa = sin(tilt);
  vec3 col = vec3(0.);
  float alpha = 0.;
  vec2 m = vec2(q.x * ca - q.y * sa, q.x * sa + q.y * ca);
  vec2 e = vec2(m.x, m.y / .26);
  float er = length(e);
  float ringed = step(.55, fract(u_seed * 3.71));
  float ring = ringed * smoothstep(1.22, 1.27, er) * (1. - smoothstep(1.50, 1.56, er)) * (.35 + texture(u_noise, vec2(er * 1.7, u_seed)).r);
  float before = step(0., m.y);
  if (rr < 1.08) {
    float z = sqrt(max(1. - rr, 0.));
    float lon = atan(m.x, z + .001) / TAU + u_spin, lat = asin(clamp(m.y, -1., 1.)) / 3.1416;
    float w = texture(u_noise, vec2(lon + u_seed, lat * (.8 + fract(u_seed * 5.3)))).r;
    float storm = texture(u_noise, vec2(lon * 2. + w * .3, lat * 2. + u_seed)).b;
    float bands = mix(5., 26., fract(u_seed * 11.7));
    float band = .5 + .5 * sin(lat * bands + (w - .5) * mix(16., 7., fract(u_seed * 11.7)));
    vec3 ground = mix(u_a, u_b, smoothstep(.15, .85, band));
    ground = mix(ground, u_c, smoothstep(.45, .8, storm));
    vec3 n = vec3(q, z), light = normalize(vec3(.62, -.52, .58));
    float day = max(dot(n, light), 0.);
    vec3 world = ground * (.07 + 1.05 * day) + mix(u_a, vec3(1.), .4) * pow(1. - z, 3.) * (.10 + 1.0 * max(dot(q, light.xy), 0.));
    float disc = 1. - smoothstep(R - .8, R + .5, r);
    ring *= 1. - disc * (1. - before);
    col = world * disc;
    alpha = disc;
  }
  vec3 rings = mix(u_b, vec3(.9), .25);
  col = mix(col, rings * .8, ring * .75);
  alpha = max(alpha, ring * .75);
  // The moon goes round once a song: its orbit, the part it has travelled, and the moon.
  if (u_moon >= 0.) {
    float orbit = u_R + 9.;
    float turn = fract(atan(p.x, -p.y) / TAU);
    float line = 1. - smoothstep(.4, 1.3, abs(r - orbit));
    float gone = step(turn, u_moon);
    vec3 tint = mix(u_a, vec3(1.), .35);
    col += line * mix(vec3(.10, .13, .17), tint * .75, gone);
    float moon = length(p - orbit * vec2(sin(u_moon * TAU), -cos(u_moon * TAU)));
    float body = 1. - smoothstep(2.4, 3.4, moon);
    col = mix(col, vec3(.93, .97, 1.), body);
    alpha = max(alpha, body);
    col += tint * exp(-moon * .35) * .5;
  }
  o = vec4(col, alpha) * u_lit;
}
"""

/** A fan: five swept blades smeared by their own speed, in its housing, lit by the gas it swallows (u_fed); on Max the housing burns amber and air streams off it. */
internal const val ROTOR = HEAD + """
in vec2 p;
uniform float u_R, u_angle, u_blur, u_max, u_pass;
uniform vec3 u_tint, u_fed;
out vec4 o;
void main() {
  float r = length(p), turn = atan(p.x, -p.y) / TAU;
  float inner = u_R - 4.;
  float t = clamp(r / inner, 0., 1.);
  float s = fract((turn - u_angle + t * t * .10) * 5.);
  float width = mix(.62, .46, t);
  float soft = .05 + u_blur * 5.;
  float blade = smoothstep(0., soft, s) * (1. - smoothstep(width, width + soft, s)) + smoothstep(1. - soft * .5, 1., s) * .5;
  blade *= (1. - smoothstep(inner - 1., inner, r)) * smoothstep(4.5, 5.5, r);
  vec3 col = u_tint * (.22 + .78 * t) * blade * .85;
  float alpha = blade * .85;
  float hub = 1. - smoothstep(3.6, 4.6, r);
  col = mix(col, u_tint, hub);
  alpha = max(alpha, hub);
  vec3 amber = vec3(1., .72, .42);
  float rim = 1. - smoothstep(.5, 1.5, abs(r - u_R + 1.));
  vec3 housing = mix(vec3(.17, .22, .29), amber, u_max);
  col = mix(col, housing, rim * mix(.9, 1., u_max));
  alpha = max(alpha, rim * .9);
  float air = fract(turn * 3. - u_angle * 1.0);
  float stream = u_max * (1. - smoothstep(.5, 1.6, abs(r - u_R - 3.5))) * smoothstep(0., .34, air) * (1. - smoothstep(.34, .36, air));
  col += amber * stream * .9;
  // The gas goes down its middle: a glow there, and on the blades as they cut through it.
  col += u_fed * (.75 * blade + .55 * (1. - t) * (1. - t)) * (1. - smoothstep(inner - 1., inner, r));
  o = vec4(col, alpha) * mix(1., .35 + .5 * max(u_max, max(u_fed.r, max(u_fed.g, u_fed.b))), u_pass);
}
"""

/**
 * Standby's horizon: the night side of a world, its cities lit, under a thin sky that takes fire
 * where the sun is about to rise. u_sun is where the sun stands and how high; u_day how far the light has come.
 */
internal const val LIMB = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform vec4 u_rect;
uniform vec3 u_sun;
uniform float u_t, u_day, u_pass;
out vec4 o;
void main() {
  vec2 px = u_rect.xy + p;
  vec2 c = vec2(640., 1880.);
  vec2 d = px - c;
  float R = 1480.;
  float h = length(d) - R;
  float near = exp(-abs(px.x - u_sun.x) / 250.);
  float nearer = exp(-abs(px.x - u_sun.x) / 120.);
  float up = max(h, 0.);
  // The air, layer on layer: a hard bright line, mint airglow, then the dawn's bands.
  vec3 air = vec3(.42, .95, .86) * exp(-up / 2.6) * (.30 + 1.3 * near * u_day);
  air += vec3(.10, .62, .52) * exp(-up / 11.) * (.20 + .15 * near);
  air += vec3(.20, .42, .95) * exp(-up / 30.) * (.07 + .55 * near * u_day);
  air += vec3(1., .50, .20) * exp(-up / 9.) * near * near * u_day * 1.1;
  air += vec3(1., .30, .44) * exp(-pow((up - 17.) / 15., 2.)) * near * u_day * .42;
  air += vec3(.52, .24, .86) * exp(-pow((up - 38.) / 24., 2.)) * near * u_day * .22;
  // The sun itself, cut by the horizon.
  float s = length(px - u_sun.xy);
  float sun = 1. - smoothstep(8., 10., s);
  air += vec3(1., .93, .80) * sun + vec3(1., .66, .34) * exp(-s / 17.) * u_day * .9 + vec3(1., .72, .45) * exp(-abs(px.y - u_sun.y) * .5 - abs(px.x - u_sun.x) * .011) * u_day * .6;
  // Bright, but never so bright that the dawn loses its colours, and gone before the quad's own top edge.
  air *= 1.15 / (1. + .62 * max(air.r, max(air.g, air.b))) * smoothstep(0., 90., p.y + u_rect.w * .5) * mix(1., .55, u_pass);
  // The ground: seas, coasts and cities, turning slowly under us, and the dawn creeping over its edge.
  float under = smoothstep(-1.2, .3, -h);
  float depth = max(-h, 0.);
  float slant = sqrt(depth / 420.);
  vec2 g = vec2(d.x / (300. + 520. * slant) + u_t * .0011, slant * .85);
  float land = texture(u_noise, g * .42 + .2).r;
  float coast = smoothstep(.47, .56, land);
  float grid = texture(u_noise, g * vec2(3.1, 4.4)).a;
  float sprawl = texture(u_noise, g * 1.7 + .6).b;
  float city = coast * smoothstep(.40, .75, sprawl) * smoothstep(.72, .97, grid) * smoothstep(.02, .22, slant);
  float cloud = smoothstep(.52, .85, texture(u_noise, g * .8 + vec2(u_t * .0009, .33)).g);
  vec3 ground = vec3(.008, .014, .026) + vec3(.010, .020, .026) * coast;
  ground += vec3(1., .74, .42) * city * .62 * (1. - .7 * u_day * near) * (1. - .8 * cloud);
  ground += vec3(.05, .075, .11) * cloud * .5;
  ground += (vec3(.10, .40, .38) * .5 + vec3(.9, .42, .22) * near * u_day) * exp(-depth / 10.) * .55;
  ground += vec3(.26, .20, .36) * exp(-depth / 70.) * nearer * u_day * .55;
  vec3 col = mix(air, ground * mix(1., .6, u_pass), under);
  o = vec4(col, under);
}
"""

/** Standby's moon at its true phase (u_phase, a turn from new to new): its seas and craters, the sun's light on it and the earth's on its night. */
internal const val LUNA = HEAD + """
in vec2 p;
uniform sampler2D u_noise;
uniform float u_R, u_phase, u_light, u_horizon, u_pass;
out vec4 o;
void main() {
  float r = length(p);
  vec2 q = p / u_R;
  float z = sqrt(max(1. - dot(q, q), 0.));
  float disc = (1. - smoothstep(u_R - .7, u_R + .5, r)) * smoothstep(-6., 6., u_horizon - p.y);
  float turn = u_phase * TAU;
  float day = smoothstep(-.06, .30, dot(vec3(q, z), vec3(sin(turn), 0., -cos(turn))));
  vec2 on = q / (.62 + .38 * z);
  float seas = smoothstep(.44, .62, texture(u_noise, on * .13 + vec2(.21, .64)).g);
  float rough = texture(u_noise, on * .62 + .3).r;
  // A few young craters, each with its rays.
  vec2 a = on - vec2(-.10, .62), b = on - vec2(-.38, -.06);
  float rays = exp(-dot(a, a) * 26.) * (.6 + .8 * texture(u_noise, vec2(atan(a.y, a.x) * .7, .2)).b) + exp(-dot(b, b) * 60.) * .7;
  vec3 face = mix(vec3(.93, .92, .88), vec3(.50, .53, .58), seas * .85) * (.80 + .30 * rough) + rays * .22;
  vec3 col = face * (day * (.62 + .38 * z) + vec3(.020, .032, .046));
  o = vec4(col * disc * mix(1., .5, u_pass), disc) * u_light;
}
"""

/** Boxes of every kind (panes, bars, dots, lines, rings): a rounded box, filled or as an edge, soft or crisp, shaded end to end. */
internal const val BOX_VERTEX = HEAD + """
layout(location = 0) in vec4 a_box;
layout(location = 1) in vec4 a_shape;
layout(location = 2) in vec4 a_from;
layout(location = 3) in vec4 a_to;
layout(location = 4) in vec2 a_glow;
layout(location = 5) in vec4 a_part;
uniform float u_flip, u_pass;
out vec2 v_p;
flat out vec4 v_box;
flat out vec4 v_from;
flat out vec4 v_to;
flat out vec2 v_glow;
void main() {
  vec2 c = mix(a_part.xy, a_part.zw, vec2(gl_VertexID & 1, gl_VertexID >> 1));
  vec2 half_ = a_box.zw + a_shape.z + 1.;
  vec2 q = c * half_;
  float ca = cos(a_shape.w), sa = sin(a_shape.w);
  vec2 at = a_box.xy + vec2(q.x * ca - q.y * sa, q.x * sa + q.y * ca);
  v_p = q;
  v_box = vec4(a_box.zw, a_shape.xy);
  v_from = a_from;
  v_to = a_to;
  v_glow = vec2(a_shape.z, a_glow.x);
  // Below zero it is light so soft that the bloom alone carries it, at a sixteenth of the pixels.
  float gain = u_pass > .5 ? abs(a_glow.y) : step(0., a_glow.y);
  v_from *= gain;
  v_to *= gain;
  // A box with no light in this pass draws no pixel at all.
  gl_Position = gain <= 0. ? vec4(2., 2., 2., 1.) : vec4(at.x / 640. - 1., (1. - at.y / 400.) * u_flip, 0., 1.);
}
"""

internal const val BOX = HEAD + """
in vec2 v_p;
flat in vec4 v_box;
flat in vec4 v_from;
flat in vec4 v_to;
flat in vec2 v_glow;
out vec4 o;
void main() {
  vec2 q = abs(v_p) - v_box.xy + v_box.z;
  float d = length(max(q, 0.)) + min(max(q.x, q.y), 0.) - v_box.z;
  if (v_box.w > 0.) d = abs(d + v_box.w * .5) - v_box.w * .5;
  float soft = v_glow.x;
  float a = soft > 0. ? exp(-max(d, 0.) * 3.2 / soft) * (1. - smoothstep(soft * .7, soft, d)) : 1. - smoothstep(-.5, .5, d);
  vec4 c = mix(v_from, v_to, clamp(v_p.x / (2. * v_box.x) + .5, 0., 1.));
  o = vec4(c.rgb * a, c.a * a * (1. - v_glow.y));
}
"""

/** Ribbons and the light under them: a strip of triangles coloured at its corners, feathered across its width. */
internal const val RIBBON_VERTEX = HEAD + """
layout(location = 0) in vec2 a_at;
layout(location = 1) in vec4 a_color;
layout(location = 2) in vec2 a_edge;
uniform float u_flip, u_pass;
out vec4 v_color;
out vec2 v_edge;
out vec2 v_at;
void main() {
  v_color = a_color * mix(1., a_edge.y > 90. ? .35 : .85, u_pass);
  v_edge = a_edge;
  v_at = a_at;
  gl_Position = vec4(a_at.x / 640. - 1., (1. - a_at.y / 400.) * u_flip, 0., 1.);
}
"""

internal const val RIBBON = HEAD + """
in vec4 v_color;
in vec2 v_edge;
in vec2 v_at;
uniform sampler2D u_noise;
uniform float u_t;
out vec4 o;
void main() {
  // The light under a line hangs in rays, as an aurora does, and they wander.
  float ray = v_edge.y > 90. ? .35 + 2.6 * texture(u_noise, vec2(v_at.x * .0105 + u_t * .006, v_at.y * .0006 + u_t * .009)).r * texture(u_noise, vec2(v_at.x * .021 - u_t * .008, .37)).b : 1.;
  o = v_color * ray * clamp((1. - abs(v_edge.x)) * v_edge.y, 0., 1.);
}
"""

/** Text that moves: glyphs from the atlas, as crisp as the still text over them, and glowing as much as they are told. */
internal const val GLYPH_VERTEX = HEAD + """
layout(location = 0) in vec4 a_box;
layout(location = 1) in vec4 a_uv;
layout(location = 2) in vec4 a_color;
layout(location = 3) in float a_glow;
uniform float u_flip, u_pass;
out vec2 v_uv;
flat out vec4 v_color;
void main() {
  vec2 c = vec2(gl_VertexID & 1, gl_VertexID >> 1);
  vec2 at = a_box.xy + c * a_box.zw;
  float gain = mix(1., a_glow, u_pass);
  v_uv = mix(a_uv.xy, a_uv.zw, c);
  v_color = a_color * gain;
  gl_Position = gain <= 0. ? vec4(2., 2., 2., 1.) : vec4(at.x / 640. - 1., (1. - at.y / 400.) * u_flip, 0., 1.);
}
"""

internal const val GLYPH = HEAD + """
in vec2 v_uv;
flat in vec4 v_color;
uniform sampler2D u_atlas;
out vec4 o;
void main() { o = v_color * texture(u_atlas, v_uv).a; }
"""
