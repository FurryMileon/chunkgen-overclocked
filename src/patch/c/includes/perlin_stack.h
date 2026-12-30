#pragma once

#include <ext_math.h>

#if defined(__AVX512VBMI__)
typedef struct {
    uint8_t perm[256], pairs[256];
    double originX, originZ, scale;
    float amplitude;
    int32_t legacy;
    uint8_t cell[];
} perlin_layer_t;
_Static_assert(sizeof(perlin_layer_t) == 544, "PerlinStack header size");

static inline int perlin_cells(int height) {
    return (height + 15) & ~15;
}

static inline void prepare_perlin_layer(perlin_layer_t *restrict layer, const uint8_t *restrict perm,
                                        double ox, double oy, double oz, double xzScale, double yScale,
                                        float amplitude, double smear, int height) {
    layer->originX = ox;
    layer->originZ = oz;
    layer->scale = xzScale;
    layer->amplitude = amplitude;
    layer->legacy = smear != 0.0;
    __builtin_memcpy(layer->perm, perm, 256);
    for (unsigned i = 0; i < 256; i++) {
        layer->pairs[i] = (uint8_t)((perm[i] & 15u) | (perm[(i + 1) & 255u] << 4));
    }
    const int step = height == 49 ? 8 : height == 97 ? 4 : 1;
    float *const fraction = (float *)(layer->cell + perlin_cells(height));
    float *const fade = fraction + height;
    for (int i = 0; i < height; i++) {
        const double y = (double)(i * step - 64) * yScale;
        const double yy = math_octave_maintainPrecision(y) + oy;
        const double fl = floor(yy), rel = yy - fl;
        const double adjust = smear == 0.0 ? 0.0 :
                floor((y >= 0.0 && y < rel ? y : rel) / smear + (double)1.0e-7f) * smear;
        layer->cell[i] = (uint8_t)(int32_t)fl;
        fraction[i] = (float)(rel - adjust);
        fade[i] = math_perlinFade((float)rel);
    }
}

static inline bool perlin_axis(int32_t start, int count, int step, double scale, double origin,
                               uint8_t *cell, float *fraction, float *fade) {
    bool inside = true;
    for (int i = 0; i < count; i++) {
        const double point = math_octave_maintainPrecision((double)(start + step * i) * scale) + origin;
        const double fl = floor(point);
        const float f = (float)(point - fl);
        inside &= f > 0.0f && f < 1.0f;
        cell[i] = (uint8_t)(int32_t)fl;
        fraction[i] = f;
        fade[i] = math_perlinFade(f);
    }
    return inside;
}

static inline __attribute__((always_inline)) bool sample_perlin_grid(
        const perlin_layer_t *restrict layers, int count, float *restrict output,
        int nx, int nz, int32_t x, int32_t z, int height, int firstY) {
    const int step = height == 384 ? 1 : 4;
    const int ny = height == 384 ? 16 : height;
    const size_t stride = sizeof(perlin_layer_t) + perlin_cells(height) + 2 * height * sizeof(float);
    for (int n = 0; n < count; n++) {
        const perlin_layer_t *layer = (const void *)((const uint8_t *)layers + n * stride);
        const float *fraction = (const float *)(layer->cell + perlin_cells(height)) + firstY;
        const float *fade = fraction + height;
        float fx[5], fz[8], dx[5], dz[8];
        uint8_t px[5], pz[8];
        if (!perlin_axis(x, nx, step, layer->scale, layer->originX, px, fx, dx) ||
            !perlin_axis(z, nz, step, layer->scale, layer->originZ, pz, fz, dz)) return false;

        c2me_perlin_perm perm, pairs;
        __builtin_memcpy(&perm, layer->perm, 256);
        __builtin_memcpy(&pairs, layer->pairs, 256);
        __m512i rows[7];
        for (int j = 0; j < (ny + 15) / 16; j++) {
            const __m128i cells = _mm_loadu_si128((const void *)(layer->cell + firstY + 16 * j));
            rows[j] = _mm512_mullo_epi32(_mm512_cvtepu8_epi32(cells), _mm512_set1_epi32(0x01010101));
        }
        float *out = output;
        for (int ix = 0; ix < nx; ix++) {
            const uint32_t a = layer->perm[px[ix]], b = layer->perm[(px[ix] + 1) & 255];
            const __m512i first = _mm512_set1_epi32((int)(a | (b << 8) |
                    (((a + 1) & 255) << 16) | (((b + 1) & 255) << 24)));
            __m512i edges[7];
            for (int j = 0; j < (ny + 15) / 16; j++)
                edges[j] = c2me_perlin_lookup(&perm, _mm512_add_epi8(rows[j], first));
            for (int iz = 0; iz < nz; iz++) {
                c2me_perlin_column(&pairs, edges, ny, pz[iz], fx[ix], fx[ix] - 1.f, dx[ix], fraction, fade,
                                   fz[iz], fz[iz] - 1.f, dz[iz], height == 97 && layer->legacy, out, layer->amplitude);
                out += ny;
            }
        }
    }
    return true;
}
#endif
