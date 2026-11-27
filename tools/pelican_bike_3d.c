/*
 * 3D Pelican Riding a Bicycle — Real-time TrueColor (24-bit RGB) Terminal Demo
 * Renders 2 vertical pixels per cell via Unicode upper half-block '▀' (U+2580)
 * using a fast C Z-buffered 3D engine (spheres, ellipsoids, capsules, toruses,
 * 2-link IK pedaling legs, spinning spoked wheels, Phong lighting + ground shadow).
 *
 * Controls:
 *   Left / Right : Orbit camera
 *   Up / Down    : Tilt camera
 *   Space        : Toggle auto-orbit
 *   + / -        : Pedal speed
 *   Q / Esc      : Quit
 */

#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <conio.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef ENABLE_VIRTUAL_TERMINAL_PROCESSING
#define ENABLE_VIRTUAL_TERMINAL_PROCESSING 0x0004
#endif

#define PI 3.14159265358979323846f
#define MAX_W 400
#define MAX_H 240  /* pixel height (2 * terminal rows) */

typedef struct { float x, y, z; } Vec3;
typedef struct { uint8_t r, g, b; } Color;

static inline Vec3 v3(float x, float y, float z) { Vec3 r = {x, y, z}; return r; }
static inline Vec3 v3_add(Vec3 a, Vec3 b) { return v3(a.x + b.x, a.y + b.y, a.z + b.z); }
static inline Vec3 v3_sub(Vec3 a, Vec3 b) { return v3(a.x - b.x, a.y - b.y, a.z - b.z); }
static inline Vec3 v3_mul(Vec3 a, float s) { return v3(a.x * s, a.y * s, a.z * s); }
static inline float v3_dot(Vec3 a, Vec3 b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
static inline Vec3 v3_cross(Vec3 a, Vec3 b) {
    return v3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x);
}
static inline float v3_len(Vec3 a) { return sqrtf(v3_dot(a, a)); }
static inline Vec3 v3_norm(Vec3 a) {
    float l = v3_len(a);
    return l > 1e-6f ? v3_mul(a, 1.0f / l) : v3(0, 1, 0);
}
static inline float clampf(float x, float lo, float hi) {
    return x < lo ? lo : (x > hi ? hi : x);
}
static inline uint8_t to_u8(float x) {
    int v = (int)(x * 255.0f + 0.5f);
    return (uint8_t)(v < 0 ? 0 : (v > 255 ? 255 : v));
}

/* Framebuffer & Z-buffer */
static Color g_fb[MAX_W * MAX_H];
static float g_zb[MAX_W * MAX_H];
static int g_pw = 160, g_ph = 80;

/* Camera basis */
static Vec3 g_cam_pos, g_cam_right, g_cam_up, g_cam_fwd;
static float g_fov = 1.65f;
static Vec3 g_light_dir;

/* Output ANSI buffer */
static char *g_outbuf = NULL;
static size_t g_outcap = 0;

static void ensure_outbuf(size_t need) {
    if (need > g_outcap) {
        g_outcap = need + 65536;
        g_outbuf = (char *)realloc(g_outbuf, g_outcap);
    }
}

static inline Vec3 world_to_cam(Vec3 p) {
    Vec3 d = v3_sub(p, g_cam_pos);
    return v3(v3_dot(d, g_cam_right), v3_dot(d, g_cam_up), v3_dot(d, g_cam_fwd));
}

static inline int project_point(Vec3 c, float *sx, float *sy) {
    if (c.z <= 0.15f) return 0;
    float scale = (g_ph * 0.5f * g_fov) / c.z;
    *sx = g_pw * 0.5f + c.x * scale;
    *sy = g_ph * 0.5f - c.y * scale;
    return 1;
}

static inline Color shade_phong(Vec3 normal_w, Vec3 view_dir_w, Color base, float spec_strength, float shininess) {
    float ndl = v3_dot(normal_w, g_light_dir);
    float diff = ndl > 0.0f ? ndl : 0.0f;
    /* Hemisphere ambient: warm sky above, cool road bounce below */
    float sky_t = normal_w.y * 0.5f + 0.5f;
    float amb_r = 0.24f + 0.14f * sky_t;
    float amb_g = 0.23f + 0.14f * sky_t;
    float amb_b = 0.30f + 0.14f * sky_t;

    /* Specular (Blinn-Phong) */
    Vec3 half_v = v3_norm(v3_add(g_light_dir, view_dir_w));
    float ndh = v3_dot(normal_w, half_v);
    float spec = (ndh > 0.0f && ndl > 0.0f) ? powf(ndh, shininess) * spec_strength : 0.0f;

    /* Rim light for crisp 3D silhouette pop */
    float rim = 1.0f - clampf(v3_dot(normal_w, view_dir_w), 0.0f, 1.0f);
    rim = rim * rim * rim * 0.28f;

    float br = base.r / 255.0f;
    float bg = base.g / 255.0f;
    float bb = base.b / 255.0f;

    float r = br * (amb_r + 0.85f * diff) + spec + rim * 0.45f;
    float g = bg * (amb_g + 0.82f * diff) + spec + rim * 0.55f;
    float b = bb * (amb_b + 0.78f * diff) + spec + rim * 0.85f;
    Color out = { to_u8(r), to_u8(g), to_u8(b) };
    return out;
}

/* Draw 3D shaded ellipsoid (axis-aligned in local space rotated around Z by roll_z) */
static void draw_ellipsoid(Vec3 center, Vec3 radii, float roll_z, Color col, float spec, float shiny) {
    Vec3 c = world_to_cam(center);
    if (c.z <= 0.25f) return;
    float max_r = radii.x > radii.y ? radii.x : radii.y;
    if (radii.z > max_r) max_r = radii.z;

    float sx, sy;
    if (!project_point(c, &sx, &sy)) return;
    float scale = (g_ph * 0.5f * g_fov) / c.z;
    float pr = max_r * scale * 1.15f + 1.5f;

    int x0 = (int)(sx - pr); if (x0 < 0) x0 = 0;
    int x1 = (int)(sx + pr); if (x1 >= g_pw) x1 = g_pw - 1;
    int y0 = (int)(sy - pr); if (y0 < 0) y0 = 0;
    int y1 = (int)(sy + pr); if (y1 >= g_ph) y1 = g_ph - 1;

    float cr = cosf(-roll_z), sr = sinf(-roll_z);
    float inv_rx2 = 1.0f / (radii.x * radii.x);
    float inv_ry2 = 1.0f / (radii.y * radii.y);
    float inv_rz2 = 1.0f / (radii.z * radii.z);
    float inv_scale = 1.0f / (g_ph * 0.5f * g_fov);

    Vec3 o_w = v3_sub(g_cam_pos, center);
    /* Rotate o_w into local space */
    Vec3 o_l = v3(o_w.x * cr - o_w.y * sr, o_w.x * sr + o_w.y * cr, o_w.z);

    for (int y = y0; y <= y1; y++) {
        float ny = (g_ph * 0.5f - (y + 0.5f)) * inv_scale;
        for (int x = x0; x <= x1; x++) {
            float nx = ((x + 0.5f) - g_pw * 0.5f) * inv_scale;
            Vec3 rd_w = v3_norm(v3_add(v3_add(v3_mul(g_cam_right, nx), v3_mul(g_cam_up, ny)), g_cam_fwd));
            Vec3 rd_l = v3(rd_w.x * cr - rd_w.y * sr, rd_w.x * sr + rd_w.y * cr, rd_w.z);

            float A = rd_l.x * rd_l.x * inv_rx2 + rd_l.y * rd_l.y * inv_ry2 + rd_l.z * rd_l.z * inv_rz2;
            float B = o_l.x * rd_l.x * inv_rx2 + o_l.y * rd_l.y * inv_ry2 + o_l.z * rd_l.z * inv_rz2;
            float C = o_l.x * o_l.x * inv_rx2 + o_l.y * o_l.y * inv_ry2 + o_l.z * o_l.z * inv_rz2 - 1.0f;
            float disc = B * B - A * C;
            if (disc < 0.0f) continue;

            float t = (-B - sqrtf(disc)) / A;
            if (t <= 0.1f) continue;

            Vec3 hit_w = v3_add(g_cam_pos, v3_mul(rd_w, t));
            float depth = v3_dot(v3_sub(hit_w, g_cam_pos), g_cam_fwd);
            int idx = y * g_pw + x;
            if (depth >= g_zb[idx]) continue;

            Vec3 hit_l = v3_add(o_l, v3_mul(rd_l, t));
            Vec3 n_l = v3(hit_l.x * inv_rx2, hit_l.y * inv_ry2, hit_l.z * inv_rz2);
            /* Rotate normal back to world */
            Vec3 n_w = v3_norm(v3(n_l.x * cr + n_l.y * sr, -n_l.x * sr + n_l.y * cr, n_l.z));

            g_zb[idx] = depth;
            g_fb[idx] = shade_phong(n_w, v3_mul(rd_w, -1.0f), col, spec, shiny);
        }
    }
}

static inline void draw_sphere(Vec3 center, float radius, Color col, float spec, float shiny) {
    draw_ellipsoid(center, v3(radius, radius, radius), 0.0f, col, spec, shiny);
}

/* Draw 3D tapered capsule (tube from p0 with r0 to p1 with r1) using smooth sphere-chain */
static void draw_capsule(Vec3 p0, Vec3 p1, float r0, float r1, Color col, float spec, float shiny) {
    Vec3 diff = v3_sub(p1, p0);
    float len = v3_len(diff);
    float min_r = r0 < r1 ? r0 : r1;
    if (min_r < 0.015f) min_r = 0.015f;
    int steps = (int)(len / (min_r * 0.55f)) + 2;
    if (steps > 40) steps = 40;
    if (steps < 2) steps = 2;

    for (int i = 0; i <= steps; i++) {
        float t = (float)i / (float)steps;
        Vec3 p = v3_add(p0, v3_mul(diff, t));
        float r = r0 + (r1 - r0) * t;
        draw_sphere(p, r, col, spec, shiny);
    }
}

/* Draw 3D torus in XY plane (wheel tire / rim) */
static void draw_wheel(Vec3 center, float radius, float tire_r, float spin_angle) {
    Color tire_col = { 34, 38, 46 };
    Color rim_col  = { 195, 205, 220 };
    Color hub_col  = { 230, 175, 65 };
    Color spoke_col = { 170, 182, 200 };

    const int segs = 36;
    for (int i = 0; i < segs; i++) {
        float a = (float)i * (2.0f * PI / segs);
        Vec3 pt = v3(center.x + cosf(a) * radius, center.y + sinf(a) * radius, center.z);
        draw_sphere(pt, tire_r, tire_col, 0.25f, 18.0f);
        Vec3 pr = v3(center.x + cosf(a) * (radius - tire_r * 0.85f),
                     center.y + sinf(a) * (radius - tire_r * 0.85f), center.z);
        draw_sphere(pr, tire_r * 0.48f, rim_col, 0.85f, 48.0f);
    }

    /* Spinning spokes */
    const int spokes = 8;
    for (int i = 0; i < spokes; i++) {
        float a = spin_angle + (float)i * (2.0f * PI / spokes);
        Vec3 edge = v3(center.x + cosf(a) * (radius - tire_r),
                       center.y + sinf(a) * (radius - tire_r), center.z);
        draw_capsule(center, edge, 0.014f, 0.014f, spoke_col, 0.7f, 32.0f);
    }

    /* Hub */
    draw_capsule(v3(center.x, center.y, center.z - 0.07f),
                 v3(center.x, center.y, center.z + 0.07f),
                 0.045f, 0.045f, hub_col, 0.9f, 48.0f);
}

/* Render sky gradient + perspective scrolling road + soft shadow under the bike */
static void render_background(float time_s, float travel_dist) {
    float inv_scale = 1.0f / (g_ph * 0.5f * g_fov);

    for (int y = 0; y < g_ph; y++) {
        float ny = (g_ph * 0.5f - (y + 0.5f)) * inv_scale;
        for (int x = 0; x < g_pw; x++) {
            float nx = ((x + 0.5f) - g_pw * 0.5f) * inv_scale;
            Vec3 rd = v3_norm(v3_add(v3_add(v3_mul(g_cam_right, nx), v3_mul(g_cam_up, ny)), g_cam_fwd));
            int idx = y * g_pw + x;
            g_zb[idx] = 1e9f;

            if (rd.y < -0.002f) {
                /* Intersect ground plane y = 0 */
                float t = -g_cam_pos.y / rd.y;
                if (t > 0.0f && t < 80.0f) {
                    float gx = g_cam_pos.x + rd.x * t;
                    float gz = g_cam_pos.z + rd.z * t;
                    float fog = expf(-t * 0.045f);

                    /* Road runs along X axis, width z in [-1.35, 1.35] */
                    float az = fabsf(gz);
                    float r, g, b;
                    if (az < 1.35f) {
                        /* Asphalt with moving lane dashes */
                        float wx = gx + travel_dist;
                        float checker = sinf(wx * 2.2f);
                        r = 0.16f; g = 0.17f; b = 0.21f;
                        if (az < 0.055f && checker > 0.15f) {
                            /* Yellow center dash */
                            r = 0.95f; g = 0.78f; b = 0.22f;
                        } else if (az > 1.24f) {
                            /* Crisp white road edge */
                            r = 0.85f; g = 0.88f; b = 0.92f;
                        } else {
                            float grain = 0.015f * sinf(wx * 9.0f) * cosf(gz * 9.0f);
                            r += grain; g += grain; b += grain;
                        }
                    } else {
                        /* Coastal grass / boardwalk stripes scrolling past */
                        float wx = gx + travel_dist;
                        int stripe = ((int)floorf(wx * 0.8f)) & 1;
                        r = stripe ? 0.14f : 0.17f;
                        g = stripe ? 0.42f : 0.48f;
                        b = stripe ? 0.26f : 0.29f;
                    }

                    /* Soft ground contact shadow under bicycle & pelican */
                    float sd = (gx * gx) / 1.55f + (gz * gz) / 0.24f;
                    if (sd < 1.0f) {
                        float sh = 0.38f + 0.62f * sd;
                        r *= sh; g *= sh; b *= sh;
                    }

                    /* Blend with horizon fog */
                    float hr = 0.96f, hg = 0.62f, hb = 0.48f;
                    r = r * fog + hr * (1.0f - fog);
                    g = g * fog + hg * (1.0f - fog);
                    b = b * fog + hb * (1.0f - fog);

                    g_fb[idx].r = to_u8(r);
                    g_fb[idx].g = to_u8(g);
                    g_fb[idx].b = to_u8(b);
                    continue;
                }
            }

            /* Sunset sky gradient + glowing sun disc */
            float h = clampf(rd.y * 1.9f, 0.0f, 1.0f);
            float sr = 0.98f * (1.0f - h) + 0.12f * h;
            float sg = 0.56f * (1.0f - h) + 0.24f * h;
            float sb = 0.45f * (1.0f - h) + 0.52f * h;

            float sun_dot = v3_dot(rd, g_light_dir);
            if (sun_dot > 0.965f) {
                float glow = clampf((sun_dot - 0.965f) / 0.025f, 0.0f, 1.0f);
                sr = sr + (1.0f - sr) * glow;
                sg = sg + (0.94f - sg) * glow;
                sb = sb + (0.72f - sb) * glow;
            } else if (sun_dot > 0.80f) {
                float halo = powf((sun_dot - 0.80f) / 0.20f, 3.0f) * 0.35f;
                sr += halo; sg += halo * 0.7f; sb += halo * 0.35f;
            }

            /* Subtle drifting clouds */
            if (rd.y > 0.08f && rd.y < 0.45f) {
                float cx = rd.x / (rd.y + 0.15f) + time_s * 0.12f;
                float cz = rd.z / (rd.y + 0.15f);
                float cl = sinf(cx * 1.7f) * cosf(cz * 1.3f + 0.5f);
                if (cl > 0.55f) {
                    float a = (cl - 0.55f) * 0.6f;
                    sr = sr * (1.0f - a) + 1.0f * a;
                    sg = sg * (1.0f - a) + 0.86f * a;
                    sb = sb * (1.0f - a) + 0.80f * a;
                }
            }

            g_fb[idx].r = to_u8(sr);
            g_fb[idx].g = to_u8(sg);
            g_fb[idx].b = to_u8(sb);
        }
    }
}

/* 2-link analytical IK in XY plane (knee bends forward, +X) */
static Vec3 solve_knee(Vec3 hip, Vec3 foot, float L1, float L2) {
    float dx = foot.x - hip.x;
    float dy = foot.y - hip.y;
    float d = sqrtf(dx * dx + dy * dy);
    if (d < 0.05f) d = 0.05f;
    if (d > L1 + L2 - 0.01f) d = L1 + L2 - 0.01f;

    float cos_a = clampf((L1 * L1 + d * d - L2 * L2) / (2.0f * L1 * d), -1.0f, 1.0f);
    float sin_a = sqrtf(1.0f - cos_a * cos_a);
    float base_ang = atan2f(dy, dx);
    float ang = base_ang + atan2f(sin_a, cos_a); /* bend knee forward (+X) */

    return v3(hip.x + cosf(ang) * L1, hip.y + sinf(ang) * L1, (hip.z + foot.z) * 0.5f);
}

/* Render the 3D Bicycle + 3D Pelican */
static void render_pelican_and_bike(float pedal_angle, float time_s) {
    /* Colors */
    Color frame_col   = { 232, 58, 72 };    /* Vibrant coral-red bike frame */
    Color chrome_col  = { 210, 220, 232 };  /* Chrome handlebars / seatpost */
    Color seat_col    = { 68, 46, 34 };     /* Saddle leather */
    Color grip_col    = { 36, 40, 48 };     /* Handlebar grips */
    Color feather_w   = { 246, 244, 236 };  /* Pelican white feathers */
    Color feather_cr  = { 232, 224, 206 };  /* Soft cream wing feathers */
    Color wing_tip    = { 58, 64, 78 };     /* Dark slate wingtips */
    Color beak_top    = { 248, 174, 42 };   /* Golden-orange upper beak */
    Color pouch_col   = { 240, 128, 36 };   /* Iconic big orange pelican pouch */
    Color leg_col     = { 244, 140, 38 };   /* Orange legs & webbed feet */
    Color eye_white   = { 252, 252, 255 };
    Color eye_pupil   = { 20, 24, 34 };

    /* Subtle suspension bobbing */
    float bob = sinf(pedal_angle * 2.0f) * 0.022f;

    /* Bike key joints (bike faces +X) */
    Vec3 rear_hub  = v3(-0.78f, 0.42f, 0.0f);
    Vec3 front_hub = v3( 0.78f, 0.42f, 0.0f);
    Vec3 bb        = v3(-0.08f, 0.40f + bob * 0.4f, 0.0f); /* bottom bracket */
    Vec3 seat_top  = v3(-0.34f, 1.02f + bob, 0.0f);
    Vec3 head_top  = v3( 0.50f, 1.06f + bob, 0.0f);
    Vec3 head_bot  = v3( 0.56f, 0.88f + bob, 0.0f);
    Vec3 bar_stem  = v3( 0.46f, 1.24f + bob, 0.0f);
    Vec3 bar_l     = v3( 0.38f, 1.26f + bob, -0.30f);
    Vec3 bar_r     = v3( 0.38f, 1.26f + bob,  0.30f);

    /* 1. Wheels */
    draw_wheel(rear_hub,  0.40f, 0.055f, -pedal_angle * 1.4f);
    draw_wheel(front_hub, 0.40f, 0.055f, -pedal_angle * 1.4f);

    /* 2. Diamond Frame */
    draw_capsule(bb, seat_top, 0.030f, 0.028f, frame_col, 0.85f, 44.0f);
    draw_capsule(bb, head_bot, 0.032f, 0.030f, frame_col, 0.85f, 44.0f);
    draw_capsule(seat_top, head_top, 0.026f, 0.026f, frame_col, 0.85f, 44.0f);
    draw_capsule(head_bot, head_top, 0.032f, 0.032f, frame_col, 0.85f, 44.0f);
    /* Rear triangle */
    draw_capsule(rear_hub, bb, 0.020f, 0.024f, frame_col, 0.8f, 40.0f);
    draw_capsule(rear_hub, seat_top, 0.020f, 0.022f, frame_col, 0.8f, 40.0f);
    /* Front fork */
    draw_capsule(v3(front_hub.x, front_hub.y, -0.05f), head_bot, 0.020f, 0.024f, frame_col, 0.85f, 44.0f);
    draw_capsule(v3(front_hub.x, front_hub.y,  0.05f), head_bot, 0.020f, 0.024f, frame_col, 0.85f, 44.0f);

    /* Handlebars & Saddle */
    draw_capsule(head_top, bar_stem, 0.024f, 0.022f, chrome_col, 0.95f, 64.0f);
    draw_capsule(bar_stem, bar_l, 0.020f, 0.020f, chrome_col, 0.95f, 64.0f);
    draw_capsule(bar_stem, bar_r, 0.020f, 0.020f, chrome_col, 0.95f, 64.0f);
    draw_capsule(bar_l, v3(bar_l.x - 0.06f, bar_l.y, bar_l.z - 0.04f), 0.028f, 0.028f, grip_col, 0.3f, 16.0f);
    draw_capsule(bar_r, v3(bar_r.x - 0.06f, bar_r.y, bar_r.z + 0.04f), 0.028f, 0.028f, grip_col, 0.3f, 16.0f);

    Vec3 saddle = v3(seat_top.x - 0.04f, seat_top.y + 0.12f, 0.0f);
    draw_capsule(seat_top, saddle, 0.022f, 0.022f, chrome_col, 0.9f, 56.0f);
    draw_ellipsoid(saddle, v3(0.16f, 0.045f, 0.085f), 0.05f, seat_col, 0.35f, 20.0f);

    /* Crankset & Pedals */
    float crank_r = 0.19f;
    Vec3 pedal_l = v3(bb.x + cosf(pedal_angle) * crank_r,
                      bb.y + sinf(pedal_angle) * crank_r, -0.15f);
    Vec3 pedal_r = v3(bb.x + cosf(pedal_angle + PI) * crank_r,
                      bb.y + sinf(pedal_angle + PI) * crank_r,  0.15f);
    draw_capsule(v3(bb.x, bb.y, -0.12f), pedal_l, 0.020f, 0.018f, chrome_col, 0.9f, 48.0f);
    draw_capsule(v3(bb.x, bb.y,  0.12f), pedal_r, 0.020f, 0.018f, chrome_col, 0.9f, 48.0f);
    draw_ellipsoid(pedal_l, v3(0.065f, 0.022f, 0.045f), 0.0f, grip_col, 0.3f, 16.0f);
    draw_ellipsoid(pedal_r, v3(0.065f, 0.022f, 0.045f), 0.0f, grip_col, 0.3f, 16.0f);

    /* =====================================================================
     * 3. THE 3D PELICAN (鹈鹕)
     * ===================================================================== */
    float lean_bob = sinf(pedal_angle * 2.0f + 0.4f) * 0.03f;
    Vec3 body_c = v3(saddle.x + 0.06f, saddle.y + 0.28f + lean_bob, 0.0f);

    /* Plump pelican torso */
    draw_ellipsoid(body_c, v3(0.36f, 0.26f, 0.23f), 0.32f, feather_w, 0.22f, 16.0f);
    /* Tail feathers */
    draw_ellipsoid(v3(body_c.x - 0.36f, body_c.y - 0.06f, 0.0f),
                   v3(0.18f, 0.08f, 0.12f), -0.35f, feather_cr, 0.2f, 14.0f);
    draw_ellipsoid(v3(body_c.x - 0.46f, body_c.y - 0.09f, 0.0f),
                   v3(0.10f, 0.05f, 0.09f), -0.45f, wing_tip, 0.2f, 14.0f);

    /* Graceful S-curved neck */
    Vec3 neck_base = v3(body_c.x + 0.24f, body_c.y + 0.14f, 0.0f);
    Vec3 neck_mid  = v3(body_c.x + 0.30f, body_c.y + 0.38f + lean_bob * 0.5f, 0.0f);
    Vec3 head_c    = v3(body_c.x + 0.38f, body_c.y + 0.58f + lean_bob * 0.8f, 0.0f);
    draw_capsule(neck_base, neck_mid, 0.115f, 0.095f, feather_w, 0.2f, 14.0f);
    draw_capsule(neck_mid, head_c,    0.095f, 0.105f, feather_w, 0.2f, 14.0f);

    /* Head + crest feather */
    draw_ellipsoid(head_c, v3(0.165f, 0.145f, 0.135f), 0.1f, feather_w, 0.25f, 18.0f);
    draw_ellipsoid(v3(head_c.x - 0.13f, head_c.y + 0.07f, 0.0f),
                   v3(0.10f, 0.045f, 0.05f), -0.35f, feather_cr, 0.2f, 14.0f);

    /* Expressive eyes (both sides) */
    Vec3 eye_l = v3(head_c.x + 0.07f, head_c.y + 0.045f, -0.105f);
    Vec3 eye_r = v3(head_c.x + 0.07f, head_c.y + 0.045f,  0.105f);
    draw_sphere(eye_l, 0.040f, eye_white, 0.6f, 32.0f);
    draw_sphere(eye_r, 0.040f, eye_white, 0.6f, 32.0f);
    draw_sphere(v3(eye_l.x + 0.022f, eye_l.y + 0.005f, eye_l.z - 0.018f), 0.022f, eye_pupil, 0.95f, 64.0f);
    draw_sphere(v3(eye_r.x + 0.022f, eye_r.y + 0.005f, eye_r.z + 0.018f), 0.022f, eye_pupil, 0.95f, 64.0f);

    /* Iconic Long Golden Beak + Big Hanging Gular Pouch (大喉囊!) */
    Vec3 beak_root = v3(head_c.x + 0.13f, head_c.y + 0.015f, 0.0f);
    Vec3 beak_tip  = v3(head_c.x + 0.64f, head_c.y - 0.04f,  0.0f);
    draw_capsule(beak_root, beak_tip, 0.052f, 0.020f, beak_top, 0.55f, 32.0f);
    /* Hooked tip */
    draw_sphere(v3(beak_tip.x + 0.015f, beak_tip.y - 0.02f, 0.0f), 0.022f, pouch_col, 0.5f, 28.0f);

    /* Big bouncy pelican throat pouch underneath the beak */
    float pouch_bounce = sinf(pedal_angle * 2.0f - 0.6f) * 0.025f;
    Vec3 pouch_c = v3(head_c.x + 0.34f, head_c.y - 0.105f + pouch_bounce, 0.0f);
    draw_ellipsoid(pouch_c, v3(0.24f, 0.125f, 0.088f), -0.14f, pouch_col, 0.35f, 22.0f);

    /* 4. Pelican Wings reaching to handlebars (steering!) */
    float wing_flap = sinf(time_s * 5.0f) * 0.03f;
    Vec3 sh_l = v3(body_c.x + 0.10f, body_c.y + 0.06f, -0.20f);
    Vec3 sh_r = v3(body_c.x + 0.10f, body_c.y + 0.06f,  0.20f);
    Vec3 elb_l = v3((sh_l.x + bar_l.x) * 0.5f - 0.05f, (sh_l.y + bar_l.y) * 0.5f + 0.08f + wing_flap, -0.34f);
    Vec3 elb_r = v3((sh_r.x + bar_r.x) * 0.5f - 0.05f, (sh_r.y + bar_r.y) * 0.5f + 0.08f - wing_flap,  0.34f);

    draw_capsule(sh_l, elb_l, 0.095f, 0.070f, feather_cr, 0.2f, 14.0f);
    draw_capsule(elb_l, bar_l, 0.065f, 0.040f, wing_tip,   0.25f, 16.0f);
    draw_capsule(sh_r, elb_r, 0.095f, 0.070f, feather_cr, 0.2f, 14.0f);
    draw_capsule(elb_r, bar_r, 0.065f, 0.040f, wing_tip,   0.25f, 16.0f);

    /* 5. Pelican Legs & Webbed Feet (2-link IK pedaling!) */
    Vec3 hip_l = v3(saddle.x + 0.02f, saddle.y + 0.04f, -0.14f);
    Vec3 hip_r = v3(saddle.x + 0.02f, saddle.y + 0.04f,  0.14f);
    Vec3 foot_l = v3(pedal_l.x, pedal_l.y + 0.04f, pedal_l.z);
    Vec3 foot_r = v3(pedal_r.x, pedal_r.y + 0.04f, pedal_r.z);

    Vec3 knee_l = solve_knee(hip_l, foot_l, 0.44f, 0.44f);
    Vec3 knee_r = solve_knee(hip_r, foot_r, 0.44f, 0.44f);

    draw_capsule(hip_l, knee_l, 0.052f, 0.042f, leg_col, 0.35f, 20.0f);
    draw_capsule(knee_l, foot_l, 0.040f, 0.032f, leg_col, 0.35f, 20.0f);
    draw_ellipsoid(v3(foot_l.x + 0.05f, foot_l.y - 0.01f, foot_l.z), v3(0.095f, 0.028f, 0.065f), 0.0f, leg_col, 0.3f, 16.0f);

    draw_capsule(hip_r, knee_r, 0.052f, 0.042f, leg_col, 0.35f, 20.0f);
    draw_capsule(knee_r, foot_r, 0.040f, 0.032f, leg_col, 0.35f, 20.0f);
    draw_ellipsoid(v3(foot_r.x + 0.05f, foot_r.y - 0.01f, foot_r.z), v3(0.095f, 0.028f, 0.065f), 0.0f, leg_col, 0.3f, 16.0f);
}

/* Fast integer to ASCII (0..255) for ultra-high ANSI emission speed */
static inline char *append_u8(char *p, uint8_t v) {
    if (v >= 100) {
        *p++ = (char)('0' + v / 100);
        v %= 100;
        *p++ = (char)('0' + v / 10);
        *p++ = (char)('0' + v % 10);
    } else if (v >= 10) {
        *p++ = (char)('0' + v / 10);
        *p++ = (char)('0' + v % 10);
    } else {
        *p++ = (char)('0' + v);
    }
    return p;
}

static size_t encode_frame_ansi(int cols, int rows, double fps, double mbps, double frame_ms, int auto_orbit) {
    ensure_outbuf((size_t)cols * (size_t)rows * 48 + 4096);
    char *p = g_outbuf;

    /* Begin Synchronized Update (DEC 2026) + Home cursor */
    memcpy(p, "\x1b[?2026h\x1b[H", 11); p += 11;

    /* Row 0: Sleek dark translucent-style Telemetry HUD */
    int hud_len = snprintf(
        p, 512,
        "\x1b[48;2;18;22;30m\x1b[38;2;97;175;239m\x1b[1m 3D PELICAN ON BICYCLE \x1b[0m"
        "\x1b[48;2;18;22;30m\x1b[38;2;152;195;121m FPS:%5.1f \x1b[38;2;229;192;123m Frame:%4.1fms "
        "\x1b[38;2;198;120;221m Stream:%5.1f MB/s \x1b[38;2;171;178;191m %dx%dpx "
        "\x1b[38;2;92;99;112m | [Arrows]Orbit [Space]Auto:%s [+/-]Speed [Q]Quit\x1b[K\r\n",
        fps, frame_ms, mbps, g_pw, g_ph, auto_orbit ? "ON" : "OFF"
    );
    p += hud_len;

    int render_rows = rows - 1;
    if (render_rows > g_ph / 2) render_rows = g_ph / 2;

    int last_fr = -1, last_fg = -1, last_fb = -1;
    int last_br = -1, last_bg = -1, last_bb = -1;

    for (int r = 0; r < render_rows; r++) {
        int y_top = r * 2;
        int y_bot = y_top + 1;
        for (int c = 0; c < cols && c < g_pw; c++) {
            Color top = g_fb[y_top * g_pw + c];
            Color bot = g_fb[y_bot * g_pw + c];

            if (top.r != last_fr || top.g != last_fg || top.b != last_fb) {
                memcpy(p, "\x1b[38;2;", 7); p += 7;
                p = append_u8(p, top.r); *p++ = ';';
                p = append_u8(p, top.g); *p++ = ';';
                p = append_u8(p, top.b); *p++ = 'm';
                last_fr = top.r; last_fg = top.g; last_fb = top.b;
            }
            if (bot.r != last_br || bot.g != last_bg || bot.b != last_bb) {
                memcpy(p, "\x1b[48;2;", 7); p += 7;
                p = append_u8(p, bot.r); *p++ = ';';
                p = append_u8(p, bot.g); *p++ = ';';
                p = append_u8(p, bot.b); *p++ = 'm';
                last_br = bot.r; last_bg = bot.g; last_bb = bot.b;
            }
            /* UTF-8 for U+2580 UPPER HALF BLOCK '▀' = E2 96 80 */
            *p++ = (char)0xE2; *p++ = (char)0x96; *p++ = (char)0x80;
        }
        if (r < render_rows - 1) {
            *p++ = '\r'; *p++ = '\n';
        }
    }

    /* Reset SGR + End Synchronized Update */
    memcpy(p, "\x1b[0m\x1b[?2026l", 12); p += 12;
    return (size_t)(p - g_outbuf);
}

int main(void) {
    HANDLE hOut = GetStdHandle(STD_OUTPUT_HANDLE);
    DWORD orig_mode = 0;
    GetConsoleMode(hOut, &orig_mode);
    SetConsoleMode(hOut, orig_mode | ENABLE_VIRTUAL_TERMINAL_PROCESSING);
    SetConsoleOutputCP(CP_UTF8);

    /* Alternate screen + hide cursor */
    DWORD written = 0;
    const char *init_seq = "\x1b[?1049h\x1b[?25l\x1b[2J";
    WriteFile(hOut, init_seq, (DWORD)strlen(init_seq), &written, NULL);

    LARGE_INTEGER freq, t_prev, t_now, t_stat;
    QueryPerformanceFrequency(&freq);
    QueryPerformanceCounter(&t_prev);
    t_stat = t_prev;

    float cam_yaw   = -0.55f;
    float cam_pitch =  0.22f;
    float cam_dist  =  3.75f;
    float pedal_ang =  0.0f;
    float speed     =  5.2f;
    float travel    =  0.0f;
    float total_t   =  0.0f;
    int auto_orbit  =  1;
    int running     =  1;

    int stat_frames = 0;
    size_t stat_bytes = 0;
    double cur_fps = 60.0, cur_mbps = 0.0, cur_ms = 16.0;

    g_light_dir = v3_norm(v3(0.65f, 0.72f, -0.52f));

    while (running) {
        /* Handle keyboard controls without blocking */
        while (_kbhit()) {
            int ch = _getch();
            if (ch == 'q' || ch == 'Q' || ch == 27) {
                running = 0;
            } else if (ch == ' ') {
                auto_orbit = !auto_orbit;
            } else if (ch == '+' || ch == '=') {
                speed = clampf(speed + 1.2f, 1.0f, 16.0f);
            } else if (ch == '-' || ch == '_') {
                speed = clampf(speed - 1.2f, 1.0f, 16.0f);
            } else if (ch == 0 || ch == 224) {
                int ext = _getch();
                if (ext == 75) { cam_yaw -= 0.12f; auto_orbit = 0; }      /* Left */
                else if (ext == 77) { cam_yaw += 0.12f; auto_orbit = 0; } /* Right */
                else if (ext == 72) { cam_pitch = clampf(cam_pitch + 0.08f, 0.05f, 0.95f); } /* Up */
                else if (ext == 80) { cam_pitch = clampf(cam_pitch - 0.08f, 0.05f, 0.95f); } /* Down */
            }
        }

        /* Query live terminal size */
        CONSOLE_SCREEN_BUFFER_INFO csbi;
        int cols = 120, rows = 36;
        if (GetConsoleScreenBufferInfo(hOut, &csbi)) {
            cols = csbi.srWindow.Right - csbi.srWindow.Left + 1;
            rows = csbi.srWindow.Bottom - csbi.srWindow.Top + 1;
        }
        if (cols < 40) cols = 40;
        if (rows < 14) rows = 14;
        g_pw = cols > MAX_W ? MAX_W : cols;
        g_ph = ((rows - 1) * 2) > MAX_H ? MAX_H : ((rows - 1) * 2);

        QueryPerformanceCounter(&t_now);
        float dt = (float)((double)(t_now.QuadPart - t_prev.QuadPart) / (double)freq.QuadPart);
        if (dt > 0.1f) dt = 0.016f;
        t_prev = t_now;

        total_t   += dt;
        pedal_ang += speed * dt;
        travel    += speed * 0.56f * dt;
        if (auto_orbit) {
            cam_yaw += 0.35f * dt;
            cam_pitch = 0.24f + 0.08f * sinf(total_t * 0.6f);
        }

        /* Camera orbit around bicycle center */
        Vec3 target = v3(0.05f, 0.95f, 0.0f);
        g_cam_pos = v3(
            target.x + sinf(cam_yaw) * cosf(cam_pitch) * cam_dist,
            target.y + sinf(cam_pitch) * cam_dist,
            target.z - cosf(cam_yaw) * cosf(cam_pitch) * cam_dist
        );
        g_cam_fwd   = v3_norm(v3_sub(target, g_cam_pos));
        g_cam_right = v3_norm(v3_cross(v3(0, 1, 0), g_cam_fwd));
        g_cam_up    = v3_cross(g_cam_fwd, g_cam_right);

        /* Render 3D scene */
        LARGE_INTEGER f0, f1;
        QueryPerformanceCounter(&f0);
        render_background(total_t, travel);
        render_pelican_and_bike(pedal_ang, total_t);
        size_t bytes = encode_frame_ansi(cols, rows, cur_fps, cur_mbps, cur_ms, auto_orbit);
        WriteFile(hOut, g_outbuf, (DWORD)bytes, &written, NULL);
        QueryPerformanceCounter(&f1);

        cur_ms = (double)(f1.QuadPart - f0.QuadPart) * 1000.0 / (double)freq.QuadPart;
        stat_frames++;
        stat_bytes += bytes;

        double stat_dt = (double)(f1.QuadPart - t_stat.QuadPart) / (double)freq.QuadPart;
        if (stat_dt >= 0.4) {
            cur_fps  = stat_frames / stat_dt;
            cur_mbps = (stat_bytes / (1024.0 * 1024.0)) / stat_dt;
            stat_frames = 0;
            stat_bytes  = 0;
            t_stat = f1;
        }
    }

    /* Restore cursor & primary screen */
    const char *exit_seq = "\x1b[0m\x1b[?25h\x1b[?1049l";
    WriteFile(hOut, exit_seq, (DWORD)strlen(exit_seq), &written, NULL);
    SetConsoleMode(hOut, orig_mode);
    free(g_outbuf);
    return 0;
}
