package com.example.vr

object VrShaders {

    // =========================================================================
    // 1. ANIMATED 360° VOLUMETRIC AURORA SKYBOX + ALPINE HORIZON & CITY LIGHTS
    // =========================================================================
    const val AURORA_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uVpMatrix;
out vec3 vDir;
void main() {
    vDir = normalize(aPosition);
    gl_Position = uVpMatrix * vec4(aPosition * 30.0, 1.0);
}
"""

    const val AURORA_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec3 vDir;
out vec4 fragColor;

uniform float uTime;
uniform float uIntensity;
uniform int uShowLandscape;
uniform vec3 uColorPrimary;
uniform vec3 uColorSecondary;
uniform vec3 uColorTertiary;

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash(i + vec2(0.0, 0.0)), hash(i + vec2(1.0, 0.0)), u.x),
        mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x),
        u.y
    );
}

float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    mat2 rot = mat2(0.80, 0.60, -0.60, 0.80);
    for (int i = 0; i < 4; i++) {
        v += a * noise(p);
        p = rot * p * 2.05;
        a *= 0.5;
    }
    return v;
}

float ridgeHeight(float az, float freq, float offset) {
    float h = sin(az * freq + offset) * 0.5 + 0.5;
    h += 0.45 * sin(az * freq * 2.13 - offset * 1.7);
    h += 0.22 * cos(az * freq * 4.71 + offset * 0.9);
    h += 0.12 * noise(vec2(az * freq * 3.0, offset));
    return h * 0.105;
}

void main() {
    vec3 d = normalize(vDir);
    float az = atan(d.x, -d.z);
    float el = asin(clamp(d.y, -1.0, 1.0));

    vec2 uv = vec2(az * 1.15, el * 2.1);
    float t = uTime * 0.28;

    vec2 warp = vec2(
        fbm(uv * 1.4 + vec2(t * 0.7, -t * 0.45)),
        fbm(uv * 1.6 + vec2(-t * 0.5, t * 0.65))
    );

    float wave1 = sin(uv.y * 3.2 + warp.x * 4.5 + t * 1.35 + sin(uv.x * 1.8 - t * 0.8));
    float wave2 = cos(uv.y * 2.6 - warp.y * 4.2 - t * 1.10 + cos(uv.x * 2.2 + t * 0.9));
    float wave3 = sin((uv.x + uv.y) * 2.4 + (warp.x - warp.y) * 3.8 + t * 0.95);

    float curtain = sin(az * 4.8 + warp.x * 3.2 + t * 0.85) * 0.5 + 0.5;
    float upperSkyMask = smoothstep(-0.08, 0.28, el);

    float ribbonViolet = smoothstep(-0.15, 0.95, wave1) * exp(-abs(el - 0.16 - 0.10 * sin(az + t)) * 1.9);
    float ribbonRed    = smoothstep(0.05, 0.98, wave2) * exp(-abs(el - 0.10 + 0.12 * cos(az * 1.3 - t * 0.9)) * 2.1);
    float ribbonBlue   = smoothstep(-0.05, 0.96, wave3) * exp(-abs(el - 0.14 - 0.08 * cos(az * 0.9 + t * 1.2)) * 1.8);

    vec3 baseVoid = vec3(0.020, 0.017, 0.044);
    vec3 aurora = vec3(0.0);
    aurora += uColorPrimary   * (ribbonViolet * (0.72 + 0.35 * curtain) + warp.x * 0.18);
    aurora += uColorSecondary * (ribbonRed    * (0.68 + 0.28 * curtain) + warp.y * 0.14);
    aurora += uColorTertiary  * (ribbonBlue   * (0.76 + 0.32 * (1.0 - curtain)) + (1.0 - warp.x) * 0.16);

    float horizon = exp(-abs(el - 0.02) * 3.6);
    vec3 horizonColor = mix(
        mix(uColorPrimary, uColorSecondary, 0.5 + 0.5 * sin(az * 1.5 + t * 1.4)),
        uColorTertiary,
        0.5 + 0.5 * cos(az * 1.2 - t * 1.1)
    );
    aurora += horizonColor * horizon * 0.42;

    vec2 starCell = floor(uv * 32.0);
    float starHash = hash(starCell);
    float star = smoothstep(0.991, 1.0, starHash) * (0.45 + 0.55 * sin(uTime * 2.2 + starHash * 42.0));
    aurora += vec3(0.88, 0.92, 1.0) * star * upperSkyMask * 0.55;

    vec3 finalCol = baseVoid + aurora * uIntensity * 0.74;

    if (uShowLandscape == 1) {
        float farPeak  = -0.02 + ridgeHeight(az, 2.2, 1.1);
        float midPeak  = -0.07 + ridgeHeight(az, 3.6, 3.8) * 0.85;
        float nearPeak = -0.14 + ridgeHeight(az, 5.4, 7.2) * 0.65;

        vec3 mistCol = mix(vec3(0.05, 0.045, 0.095), horizonColor * 0.35, 0.55);

        if (el < farPeak) {
            float depth = clamp((farPeak - el) * 8.0, 0.0, 1.0);
            finalCol = mix(mistCol * 1.25, vec3(0.032, 0.030, 0.062), depth);
        }
        if (el < midPeak) {
            float depth = clamp((midPeak - el) * 10.0, 0.0, 1.0);
            finalCol = mix(mistCol * 0.85, vec3(0.020, 0.019, 0.038), depth);
        }
        if (el < nearPeak) {
            float depth = clamp((nearPeak - el) * 12.0, 0.0, 1.0);
            finalCol = mix(vec3(0.018, 0.016, 0.028), vec3(0.010, 0.009, 0.016), depth);

            vec2 cityGrid = vec2(az * 75.0, el * 95.0);
            vec2 cCell = floor(cityGrid);
            vec2 cLocal = fract(cityGrid) - 0.5;
            float ch = hash(cCell);
            if (ch > 0.945 && el > -0.26) {
                float twinkle = 0.72 + 0.28 * sin(uTime * 3.0 + ch * 80.0);
                float spot = smoothstep(0.32, 0.04, length(cLocal));
                vec3 warmTown = mix(vec3(1.0, 0.72, 0.36), vec3(1.0, 0.88, 0.68), fract(ch * 17.0));
                finalCol += warmTown * spot * twinkle * 0.95;
            }
        }
    } else {
        float floorMask = smoothstep(-0.12, -0.52, d.y);
        if (floorMask > 0.001) {
            vec2 floorUv = d.xz / max(0.05, -d.y);
            vec2 grid = abs(fract(floorUv * 0.85 - 0.5) - 0.5) / 0.045;
            float line = 1.0 - min(min(grid.x, grid.y), 1.0);
            float distFade = exp(-length(floorUv) * 0.22);
            vec3 gridColor = mix(uColorPrimary, uColorTertiary, 0.5 + 0.5 * sin(t + floorUv.x * 0.5));
            finalCol += gridColor * line * distFade * floorMask * 0.24;
        }
    }

    finalCol = finalCol / (finalCol + vec3(0.65));
    finalCol = pow(finalCol, vec3(0.94));
    fragColor = vec4(finalCol, 1.0);
}
"""

    // =========================================================================
    // 2. REALISTIC COZY ARCHITECTURAL LOFT SHADER (PBR + BUMP + CONTACT SHADOWS)
    // =========================================================================
    const val ROOM_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aTexCoord;
layout(location = 3) in float aMatId;

uniform mat4 uVpMatrix;
uniform mat4 uModelMatrix;

out vec3 vWorldPos;
out vec3 vNormal;
out vec2 vUv;
out float vMatId;

void main() {
    vec4 wp = uModelMatrix * vec4(aPosition, 1.0);
    vWorldPos = wp.xyz;
    vNormal = normalize(mat3(uModelMatrix) * aNormal);
    vUv = aTexCoord;
    vMatId = aMatId;
    gl_Position = uVpMatrix * wp;
}
"""

    const val ROOM_FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec3 vWorldPos;
in vec3 vNormal;
in vec2 vUv;
in float vMatId;

out vec4 fragColor;

uniform float uTime;
uniform float uWarmth;
uniform float uChaletTone;
uniform float uHighlight;
uniform int uLightingPreset;     // 0=Cosy 2700K, 1=Aurore Néon, 2=Cinéma, 3=Crépuscule Doré
uniform vec3 uScreenLightColor;  // Real-time dynamic bounce light emitted by floating VR screens
uniform float uScreenLightIntensity;
uniform vec3 uCameraPos;
uniform vec3 uColorPrimary;
uniform vec3 uColorSecondary;
uniform vec3 uColorTertiary;

vec3 acesToneMap(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

float hash21(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i), hash21(i + vec2(1.0, 0.0)), u.x),
        mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), u.x),
        u.y
    );
}

float woodGrain(vec2 uv, float stretch) {
    vec2 p = vec2(uv.x * 2.8, uv.y * stretch);
    float n = vnoise(p * 1.5) * 0.6 + vnoise(p * 4.5) * 0.25 + vnoise(p * 12.0) * 0.15;
    float rings = sin((uv.x * 16.0 + n * 5.2)) * 0.5 + 0.5;
    float fineFiber = vnoise(vec2(uv.x * 52.0, uv.y * 6.5));
    return mix(rings, fineFiber, 0.35);
}

vec3 computePointLight(
    vec3 lightPos, vec3 lightColor, float intensity, float radius,
    vec3 pos, vec3 N, vec3 V, vec3 albedo, float roughness, float metallic
) {
    vec3 L = lightPos - pos;
    float dist = length(L);
    L /= max(dist, 0.001);
    float atten = 1.0 / (1.0 + (dist * dist) / max(radius * radius, 0.05));
    float NdotL = max(dot(N, L), 0.0);

    vec3 H = normalize(L + V);
    float shininess = mix(112.0, 8.0, roughness);
    float spec = pow(max(dot(N, H), 0.0), shininess) * mix(0.90, 0.07, roughness);
    vec3 specCol = mix(vec3(1.0), albedo, metallic);

    return (albedo * NdotL + specCol * spec) * lightColor * intensity * atten;
}

void main() {
    int mat = int(vMatId + 0.5);
    vec3 N = normalize(vNormal);
    vec3 V = normalize(uCameraPos - vWorldPos);

    float flicker = 0.86
        + 0.08 * sin(uTime * 7.3)
        + 0.05 * sin(uTime * 13.7 + 1.2)
        + 0.04 * cos(uTime * 21.1);

    // Emissive Materials
    if (mat == 10) {
        vec2 fuv = vUv;
        float t = uTime * 3.0;
        float n1 = vnoise(vec2(fuv.x * 12.0, fuv.y * 4.8 - t));
        float n2 = vnoise(vec2(fuv.x * 24.0 + 3.1, fuv.y * 8.5 - t * 1.55));
        float flameShape = (1.0 - fuv.y) + (n1 * 0.44 + n2 * 0.25 - 0.30);
        float edgeMask = smoothstep(0.0, 0.12, fuv.x) * smoothstep(1.0, 0.88, fuv.x);
        float flame = smoothstep(0.22, 0.70, flameShape) * edgeMask;
        float embers = smoothstep(0.34, 0.0, fuv.y) * (0.65 + 0.35 * n2) * edgeMask;

        vec3 fireCol = vec3(0.035, 0.014, 0.008);
        fireCol += vec3(0.98, 0.24, 0.04) * embers * 1.35;
        vec3 outerFlame = vec3(1.00, 0.40, 0.07);
        vec3 coreFlame  = vec3(1.00, 0.90, 0.56);
        fireCol += mix(outerFlame, coreFlame, smoothstep(0.42, 0.90, flame)) * flame * 1.95;
        fragColor = vec4(fireCol * (0.55 + 0.55 * uWarmth), 1.0);
        return;
    }

    if (mat == 4) {
        float grad = mix(1.08, 0.72, vUv.y);
        vec3 warmBulb = vec3(1.00, 0.78, 0.48) * (0.75 + 0.78 * uWarmth) * grad;
        if (uHighlight > 0.01) {
            float hlRim = pow(1.0 - max(dot(N, V), 0.0), 2.0);
            warmBulb += vec3(0.32, 0.96, 1.0) * (hlRim * 0.85 + 0.14) * uHighlight;
        }
        fragColor = vec4(warmBulb, 1.0);
        return;
    }

    if (mat == 15) {
        vec3 spotCol = vec3(1.00, 0.84, 0.60) * (0.68 + 0.68 * uWarmth);
        fragColor = vec4(spotCol, 1.0);
        return;
    }

    if (mat == 14) {
        // Soft warm-amber + aurora switch-plate backlight bleed & mouse DPI micro-LED
        vec3 keyGlow = mix(vec3(1.0, 0.72, 0.42), mix(uColorPrimary, uColorTertiary, vUv.x), 0.36);
        float pulse = 0.88 + 0.12 * sin(uTime * 1.8 + vUv.x * 4.0);
        fragColor = vec4(keyGlow * (0.55 + 0.45 * uWarmth) * pulse, 1.0);
        return;
    }

    if (mat == 18) {
        // Minimalist Warm-Amber Nixie / LED Digital Desk Clock Face
        vec3 clockBg = vec3(0.04, 0.032, 0.030);
        float colonBlink = 0.45 + 0.55 * step(0.5, fract(uTime * 0.8));
        float d1 = smoothstep(0.05, 0.015, length(vUv - vec2(0.50, 0.62)));
        float d2 = smoothstep(0.05, 0.015, length(vUv - vec2(0.50, 0.38)));
        // Sleek stylized glowing amber digit bars
        float bars = 0.0;
        for (int k = 0; k < 4; k++) {
            float bx = (k < 2) ? (0.18 + float(k) * 0.17) : (0.65 + float(k - 2) * 0.17);
            vec2 q = abs(vUv - vec2(bx, 0.50));
            float outer = smoothstep(0.058, 0.046, q.x) * smoothstep(0.26, 0.22, q.y);
            float hole  = smoothstep(0.032, 0.022, q.x) * smoothstep(0.18, 0.14, q.y);
            bars += max(0.0, outer - hole);
        }
        vec3 amber = vec3(1.0, 0.64, 0.22) * (0.9 + 0.5 * uWarmth);
        vec3 clkCol = clockBg + amber * clamp(bars + (d1 + d2) * colonBlink, 0.0, 1.0);
        if (uHighlight > 0.01) {
            clkCol += vec3(0.28, 0.92, 1.0) * 0.28 * uHighlight;
        }
        fragColor = vec4(clkCol, 1.0);
        return;
    }

    // Standard Procedural PBR + Micro-Bump Perturbation
    vec3 albedo = vec3(0.2);
    float roughness = 0.55;
    float metallic = 0.0;

    if (mat == 1) {
        float g = woodGrain(vUv, 1.6);
        float gx = woodGrain(vUv + vec2(0.012, 0.0), 1.6) - g;
        N = normalize(N + vec3(gx * 0.14, 0.0, gx * 0.08));
        vec3 darkWalnut  = mix(vec3(0.13, 0.068, 0.036), vec3(0.19, 0.092, 0.040), uChaletTone);
        vec3 lightWalnut = mix(vec3(0.32, 0.182, 0.100), vec3(0.43, 0.230, 0.110), uChaletTone);
        albedo = mix(darkWalnut, lightWalnut, g);
        roughness = mix(0.24, 0.40, g);
    } else if (mat == 2) {
        float grain = vnoise(vUv * 55.0);
        albedo = vec3(0.072, 0.068, 0.084) + vec3(grain * 0.045);
        // Subtle warm saddle stitch near outer perimeter
        vec2 edge = min(fract(vUv * 0.5), 1.0 - fract(vUv * 0.5));
        float stitch = step(min(edge.x, edge.y), 0.014) * step(0.5, fract((vUv.x + vUv.y) * 32.0));
        albedo = mix(albedo, vec3(0.38, 0.26, 0.16), stitch * 0.35);
        roughness = 0.68;
    } else if (mat == 3) {
        float speckle = vnoise(vUv * 42.0) * 0.045;
        albedo = vec3(0.78, 0.74, 0.68) - vec3(speckle);
        roughness = 0.36;
    } else if (mat == 5) {
        float vein = abs(vUv.x - 0.5);
        float centerRib = smoothstep(0.06, 0.0, vein);
        float sideVeins = sin(vUv.y * 28.0 - vein * 18.0) * 0.5 + 0.5;
        albedo = mix(vec3(0.05, 0.21, 0.10), vec3(0.14, 0.38, 0.18), vUv.y * 0.55 + centerRib * 0.35 + sideVeins * 0.10);
        roughness = 0.38;
    } else if (mat == 6) {
        float slatPhase = fract(vUv.x * 16.0);
        float isSlat = smoothstep(0.18, 0.24, slatPhase) * smoothstep(0.96, 0.90, slatPhase);
        float bevel = (smoothstep(0.18, 0.28, slatPhase) - smoothstep(0.86, 0.96, slatPhase));
        N = normalize(N + vec3(0.0, 0.0, (bevel - 0.5) * 0.22));
        float g = woodGrain(vec2(vUv.x * 4.0, vUv.y * 2.5), 1.4);
        vec3 slatWood = mix(vec3(0.19, 0.11, 0.06), vec3(0.37, 0.215, 0.112), g);
        vec3 darkFelt = vec3(0.030, 0.028, 0.040);
        albedo = mix(darkFelt, slatWood, isSlat);
        roughness = mix(0.94, 0.40, isSlat);
    } else if (mat == 7) {
        float plankRow = floor(vUv.y * 9.0);
        float stagger = mod(plankRow, 2.0) * 0.5;
        vec2 pUv = vec2(vUv.x * 3.0 + stagger, vUv.y * 9.0);
        vec2 cell = fract(pUv);
        float seam = smoothstep(0.02, 0.045, cell.x) * smoothstep(0.98, 0.955, cell.x)
                   * smoothstep(0.03, 0.07, cell.y) * smoothstep(0.97, 0.93, cell.y);
        float tint = hash21(floor(pUv)) * 0.16;
        float g = woodGrain(pUv * vec2(1.0, 0.35), 2.2);
        vec3 oakBase = mix(vec3(0.16, 0.096, 0.056), vec3(0.29, 0.18, 0.102), g) + vec3(tint * 0.45, tint * 0.30, tint * 0.16);
        albedo = oakBase * (0.42 + 0.58 * seam);
        roughness = mix(0.55, 0.26, seam);
    } else if (mat == 8) {
        albedo = vec3(0.062, 0.062, 0.076);
        roughness = 0.34;
        metallic = 0.58;
    } else if (mat == 9) {
        float weave = sin(vUv.x * 130.0) * sin(vUv.y * 130.0) * 0.045 + vnoise(vUv * 45.0) * 0.06;
        albedo = vec3(0.45, 0.40, 0.35) + vec3(weave);
        roughness = 0.95;
    } else if (mat == 11) {
        float plaster = vnoise(vUv * 18.0) * 0.035;
        albedo = mix(vec3(0.14, 0.125, 0.135), vec3(0.22, 0.16, 0.11), uChaletTone) + vec3(plaster);
        roughness = 0.88;
    } else if (mat == 12) {
        albedo = vec3(0.86, 0.66, 0.33);
        roughness = 0.22;
        metallic = 0.90;
    } else if (mat == 13) {
        albedo = vec3(0.055, 0.025, 0.012);
        roughness = 0.08;
    } else if (mat == 16) {
        // Deep Forest-Green Cloth Hardcover / Cushion
        albedo = vec3(0.09, 0.24, 0.17) + vec3(vnoise(vUv * 40.0) * 0.03);
        roughness = 0.82;
    } else if (mat == 17) {
        // Warm Terracotta-Burgundy Book / Cork Coaster
        albedo = vec3(0.38, 0.16, 0.12) + vec3(vnoise(vUv * 48.0) * 0.04);
        roughness = 0.80;
    } else if (mat == 19) {
        // Minimalist Warm Modern Abstract Gallery Artwork
        float arch = smoothstep(0.32, 0.30, length((vUv - vec2(0.46, 0.44)) * vec2(1.0, 0.78)));
        float sun  = smoothstep(0.16, 0.14, length(vUv - vec2(0.68, 0.66)));
        vec3 canvas = vec3(0.76, 0.71, 0.64);
        canvas = mix(canvas, vec3(0.16, 0.12, 0.14), arch);
        canvas = mix(canvas, vec3(0.82, 0.44, 0.22), sun);
        albedo = canvas;
        roughness = 0.78;
    } else if (mat == 20) {
        // Soft Warm-Linen Drape Curtains
        float weave = vnoise(vUv * vec2(25.0, 90.0)) * 0.05;
        albedo = vec3(0.48, 0.44, 0.40) + vec3(weave);
        roughness = 0.92;
    } else if (mat == 21) {
        // Dark Soil / Glowing Hearth Lava Stones
        float stone = vnoise(vUv * 24.0);
        albedo = vec3(0.06, 0.045, 0.038) + vec3(stone * 0.04);
        roughness = 0.90;
    } else if (mat == 22) {
        // Sculpted Matte PBT Dark-Graphite Keycaps & Mouse Click Paddles
        float pbtGrain = vnoise(vUv * 85.0) * 0.025;
        vec2 kEdge = min(vUv, 1.0 - vUv);
        float edgeBevel = smoothstep(0.0, 0.12, min(kEdge.x, kEdge.y));
        albedo = mix(vec3(0.16, 0.155, 0.18), vec3(0.105, 0.102, 0.122), edgeBevel) + vec3(pbtGrain);
        roughness = 0.48;
        metallic = 0.08;
    } else if (mat == 23) {
        // Satin Soft-Touch Ergonomic Obsidian Wireless Mouse Shell
        float micro = vnoise(vUv * 70.0) * 0.015;
        albedo = vec3(0.085, 0.088, 0.105) + vec3(micro);
        roughness = 0.30;
        metallic = 0.22;
    } else if (mat == 24) {
        // Tactile High-Bounce Prism Sphere (Glossy Aurora Swirl Elastomer)
        float band = smoothstep(0.42, 0.58, 0.5 + 0.5 * sin(vUv.x * 18.8495 + vUv.y * 12.566 + uTime * 1.4));
        vec3 swirl = mix(uColorPrimary * 1.15, vec3(0.18, 0.92, 0.96), band);
        albedo = mix(swirl, uColorSecondary * 1.1, 0.22 + 0.22 * sin(vUv.y * 9.42));
        roughness = 0.20;
        metallic = 0.14;
    } else if (mat == 25) {
        // Interactive Faceted Prism Cube (Obsidian-Titanium Core with Luminous Aurora Edge)
        vec2 cEdge = min(fract(vUv), 1.0 - fract(vUv));
        float borderGlow = smoothstep(0.14, 0.03, min(cEdge.x, cEdge.y));
        vec3 core = vec3(0.09, 0.08, 0.16);
        vec3 edgeCol = mix(uColorTertiary * 1.35, vec3(0.32, 0.98, 1.0), 0.55);
        albedo = mix(core, edgeCol, borderGlow * 0.88);
        roughness = mix(0.24, 0.14, borderGlow);
        metallic = mix(0.75, 0.25, borderGlow);
    }

    vec3 auroraWindowCol = mix(
        mix(uColorPrimary, uColorSecondary, 0.5 + 0.5 * sin(uTime * 0.55)),
        uColorTertiary,
        0.5 + 0.5 * cos(uTime * 0.42)
    );

    // Analytical Architectural Ambient Occlusion + Static Lamp Contact Shadows
    float wallDist = min(4.6 - abs(vWorldPos.x), min(3.25 - vWorldPos.z, vWorldPos.z + 4.35));
    float cornerAo = clamp(0.50 + wallDist * 0.24, 0.50, 1.0);
    float floorAo = clamp(0.64 + (vWorldPos.y + 1.35) * 0.36, 0.64, 1.0);
    float contactShadow = 1.0;

    // Grounded soft contact shadows under static left & right brass lamps
    if (mat == 1 && vWorldPos.y > -0.68 && vWorldPos.y < -0.63 && abs(vWorldPos.z + 1.22) < 0.52) {
        float dLampL = smoothstep(0.08, 0.20, length(vWorldPos.xz - vec2(-1.18, -1.46)));
        float dLampR = smoothstep(0.08, 0.20, length(vWorldPos.xz - vec2( 1.18, -1.46)));
        contactShadow = mix(0.55, 1.0, dLampL * dLampR);
    }

    float ao = cornerAo * floorAo * contactShadow;

    // Adapt room light balance per VrLightingPreset for dramatic, distinct atmospheric moods!
    float lampScale = 1.0;
    float fireScale = 1.0;
    float auroraScale = 1.0;
    float screenBounceScale = 1.0;
    vec3 windowKeyCol = auroraWindowCol;

    if (uLightingPreset == 1) {
        // Aurore Néon Studio: rich cyan/violet bounce + crisp dramatic contrast
        lampScale = 0.52;
        fireScale = 0.70;
        auroraScale = 1.85;
        screenBounceScale = 1.55;
    } else if (uLightingPreset == 2) {
        // Cinéma Immersion: dim room lights, floating screens drive the room illumination!
        lampScale = 0.28;
        fireScale = 0.55;
        auroraScale = 0.65;
        screenBounceScale = 2.15;
    } else if (uLightingPreset == 3) {
        // Crépuscule Doré: warm sunset golden-amber rays flooding through panoramic window
        lampScale = 1.15;
        fireScale = 1.35;
        auroraScale = 1.95;
        screenBounceScale = 0.85;
        windowKeyCol = mix(vec3(1.0, 0.58, 0.26), vec3(1.0, 0.78, 0.48), 0.5 + 0.5 * sin(uTime * 0.35));
    }

    // Dual-Hemisphere Ambient (warm floor bounce + cool/golden ceiling skylight)
    float hemi = N.y * 0.5 + 0.5;
    vec3 floorBounceAmb = vec3(0.20, 0.13, 0.085) * (0.40 + 0.55 * uWarmth) * (0.55 + 0.45 * lampScale);
    vec3 skyAmb = windowKeyCol * (0.095 * auroraScale);
    vec3 lit = albedo * mix(floorBounceAmb, skyAmb + floorBounceAmb * 0.65, hemi) * ao;

    // Warm 2700K Desk Lamps (Left & Right)
    vec3 lampCol = vec3(1.00, 0.73, 0.42);
    lit += computePointLight(vec3(-1.18, -0.28, -1.46), lampCol, 1.38 * uWarmth * lampScale, 1.65, vWorldPos, N, V, albedo, roughness, metallic);
    lit += computePointLight(vec3( 1.18, -0.28, -1.46), lampCol, 1.38 * uWarmth * lampScale, 1.65, vWorldPos, N, V, albedo, roughness, metallic);

    // Flickering Cozy Linear Fireplace Hearth (alive harmonic glow across floor & desk)
    vec3 fireLightCol = vec3(1.00, 0.46, 0.14);
    lit += computePointLight(vec3(0.0, -0.84, -3.45), fireLightCol, 2.70 * uWarmth * flicker * fireScale, 2.55, vWorldPos, N, V, albedo, roughness, metallic);

    // Warm Under-Desk Cove Halo & Overhead Architectural Fill
    lit += computePointLight(vec3(0.0, -0.82, -1.48), vec3(1.0, 0.68, 0.34), 0.80 * uWarmth * lampScale, 1.35, vWorldPos, N, V, albedo, roughness, metallic);
    lit += computePointLight(vec3(0.0,  2.05, -0.95), vec3(1.0, 0.82, 0.58), 0.96 * uWarmth * lampScale, 3.40, vWorldPos, N, V, albedo, roughness, metallic);

    // Gallery Picture Light on Left Wall
    lit += computePointLight(vec3(-4.2, 1.12, 1.35), vec3(1.0, 0.78, 0.48), 0.90 * uWarmth * lampScale, 1.55, vWorldPos, N, V, albedo, roughness, metallic);

    // Panoramic Window Key Spill (Aurora or Golden Hour sunset)
    lit += computePointLight(vec3(0.0, 0.85, -5.0), windowKeyCol, 1.75 * auroraScale, 4.9, vWorldPos, N, V, albedo, roughness, metallic);

    // REAL-TIME DYNAMIC FLOATING SCREEN AREA-LIGHT BOUNCE onto walnut desk, keyboard, mouse & 3D objects!
    float scrBounce = uScreenLightIntensity * screenBounceScale;
    if (scrBounce > 0.02) {
        lit += computePointLight(vec3(0.0, 0.18, -2.05), uScreenLightColor, 1.55 * scrBounce, 2.75, vWorldPos, N, V, albedo, roughness, metallic);
        // Subtle twin side-wing screen spill
        lit += computePointLight(vec3(-1.35, 0.16, -1.75), mix(uScreenLightColor, uColorPrimary, 0.45), 0.65 * scrBounce, 2.10, vWorldPos, N, V, albedo, roughness, metallic);
        lit += computePointLight(vec3( 1.35, 0.16, -1.75), mix(uScreenLightColor, uColorTertiary, 0.45), 0.65 * scrBounce, 2.10, vWorldPos, N, V, albedo, roughness, metallic);
    }

    // Schlick Fresnel Specular Reflection of Warm Room, Screen Glow & Aurora Sky
    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 4.0);
    float gloss = (1.0 - roughness) * (1.0 - roughness);
    vec3 envRefl = mix(vec3(1.0, 0.66, 0.36) * 0.34 * uWarmth * lampScale, windowKeyCol * 0.48 * auroraScale, 0.55)
                 + uScreenLightColor * (0.28 * scrBounce);
    lit += envRefl * fresnel * gloss * 0.82;

    // Subtle self-illumination on Prism interactive toys (mat 24 & 25)
    if (mat == 24) {
        lit += albedo * 0.32;
    } else if (mat == 25) {
        vec2 cEdge = min(fract(vUv), 1.0 - fract(vUv));
        float edgeGlow = smoothstep(0.13, 0.03, min(cEdge.x, cEdge.y));
        lit += mix(uColorTertiary, vec3(0.32, 0.98, 1.0), 0.55) * edgeGlow * 0.65;
    }

    // Crisp holographic cyan rim glow when an interactive 3D object is hovered or grabbed!
    if (uHighlight > 0.01) {
        float hlRim = pow(1.0 - max(dot(N, V), 0.0), 2.0);
        vec3 hlCol = mix(vec3(0.30, 0.96, 1.0), vec3(0.88, 0.42, 1.0), 0.22);
        lit += hlCol * (hlRim * 1.25 + 0.18) * uHighlight;
    }

    // Gentle atmospheric room depth haze for richer 3D sense of scale
    float camDist = length(uCameraPos - vWorldPos);
    float haze = smoothstep(3.8, 10.5, camDist) * 0.22;
    lit = mix(lit, windowKeyCol * 0.16 + vec3(0.03, 0.025, 0.05), haze);

    // Cinematic ACES Filmic Tone Mapping + OLED Gamma Polish
    lit = acesToneMap(lit * 1.12);
    lit = pow(lit, vec3(0.94));
    fragColor = vec4(lit, 1.0);
}
"""

    // =========================================================================
    // 3. PANORAMIC RAIN-BEADED GLASS WINDOW SHADER
    // =========================================================================
    const val RAIN_WINDOW_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uVpMatrix;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = uVpMatrix * vec4(aPosition, 1.0);
}
"""

    const val RAIN_WINDOW_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform float uTime;
uniform float uRainActive;
uniform float uWarmth;
uniform vec3 uColorPrimary;
uniform vec3 uColorSecondary;
uniform vec3 uColorTertiary;

float hash21(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

float rainLayer(vec2 uv, float t, vec2 scale) {
    vec2 st = uv * scale;
    float colId = floor(st.x);
    float colRand = hash21(vec2(colId, scale.x));
    st.y -= t * (0.28 + colRand * 0.38) + colRand * 10.0;

    vec2 cellId = floor(st);
    vec2 gv = fract(st) - 0.5;
    float n = hash21(cellId + vec2(colId * 13.7, 0.0));

    float xOff = (n - 0.5) * 0.55 + sin(st.y * 2.5 + n * 6.28) * 0.08;
    float yOff = sin(t * 1.4 + n * 18.0) * 0.25;
    vec2 dropPos = gv - vec2(xOff, yOff);
    dropPos.y *= 1.45;

    float d = length(dropPos);
    float mainDrop = smoothstep(0.14, 0.04, d);
    float trailMask = smoothstep(0.05, 0.0, abs(gv.x - xOff)) * smoothstep(yOff, yOff - 0.45, gv.y) * smoothstep(yOff - 0.48, yOff - 0.25, gv.y);
    float microDots = smoothstep(0.055, 0.015, length(vec2(gv.x - xOff, fract(gv.y * 5.0) - 0.5) * vec2(1.0, 0.35))) * trailMask;

    return (mainDrop + microDots * 0.45) * step(0.42, n);
}

void main() {
    float diagSheen = pow(max(0.0, 1.0 - abs(vUv.x * 0.85 + vUv.y * 0.55 - 0.65) * 2.2), 3.0);
    vec3 tint = mix(vec3(1.0, 0.78, 0.52) * uWarmth, mix(uColorPrimary, uColorTertiary, vUv.x), 0.55);

    float drops = 0.0;
    if (uRainActive > 0.01) {
        drops += rainLayer(vUv, uTime * 0.85, vec2(36.0, 14.0)) * 0.85;
        drops += rainLayer(vUv + vec2(0.37, 0.19), uTime * 1.15, vec2(62.0, 24.0)) * 0.55;
        drops *= uRainActive;
    }

    vec3 dropColor = mix(tint * 1.35, vec3(0.95, 0.96, 1.0), 0.55);
    vec3 col = tint * diagSheen * 0.12 + dropColor * drops * 0.75;
    float alpha = clamp(diagSheen * 0.045 + drops * 0.46, 0.0, 0.65);

    if (alpha < 0.004) discard;
    fragColor = vec4(col, alpha);
}
"""

    // =========================================================================
    // 4. COZY ATMOSPHERIC PARTICLES (COFFEE STEAM & WARM DUST MOTES)
    // =========================================================================
    const val PARTICLES_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in float aSeed;
layout(location = 2) in float aType;

uniform mat4 uVpMatrix;
uniform float uTime;

out float vAlpha;
out float vType;

void main() {
    vec3 pos = aPosition;
    vType = aType;

    if (aType > 0.5) {
        float life = fract(uTime * 0.24 + aSeed);
        pos.y += life * 0.36;
        pos.x += sin(life * 5.2 + aSeed * 12.0 + uTime * 1.4) * 0.032 * life;
        pos.z += cos(life * 4.4 + aSeed * 9.0 - uTime * 1.1) * 0.025 * life;
        vAlpha = sin(life * 3.14159) * 0.26;
        gl_PointSize = mix(10.0, 36.0, life);
    } else {
        pos.x += sin(uTime * 0.25 + aSeed * 3.1) * 0.18;
        pos.y += cos(uTime * 0.19 + aSeed * 2.3) * 0.12;
        pos.z += sin(uTime * 0.21 + aSeed * 1.7) * 0.15;
        vAlpha = (0.35 + 0.35 * sin(uTime * 1.3 + aSeed * 9.0)) * 0.45;
        gl_PointSize = 5.5 + 3.5 * sin(aSeed * 5.0);
    }

    gl_Position = uVpMatrix * vec4(pos, 1.0);
}
"""

    const val PARTICLES_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in float vAlpha;
in float vType;
out vec4 fragColor;

uniform float uWarmth;

void main() {
    vec2 c = gl_PointCoord - vec2(0.5);
    float r = length(c);
    if (r > 0.5) discard;

    float soft = exp(-r * r * (vType > 0.5 ? 10.0 : 18.0));
    vec3 col = vType > 0.5
        ? vec3(0.96, 0.91, 0.86)
        : vec3(1.00, 0.82, 0.55) * (0.65 + 0.45 * uWarmth);

    fragColor = vec4(col, soft * vAlpha);
}
"""

    // =========================================================================
    // 5. 3D RIGGED ANATOMICAL HAND PBR & HOLOGRAPHIC FRESNEL RIM SHADER
    // =========================================================================
    const val HAND_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;

uniform mat4 uMvpMatrix;
uniform mat4 uModelMatrix;

out vec3 vWorldPos;
out vec3 vNormal;

void main() {
    vec4 wp = uModelMatrix * vec4(aPosition, 1.0);
    vWorldPos = wp.xyz;
    // Correct normal orientation even for non-uniformly scaled tapered bone capsules
    vNormal = normalize(mat3(uModelMatrix) * aNormal);
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
}
"""

    const val HAND_FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec3 vWorldPos;
in vec3 vNormal;

uniform vec3 uCameraPos;
uniform vec3 uBaseColor;
uniform vec3 uRimColor;
uniform float uEmissive;
uniform float uAlpha;

out vec4 fragColor;

void main() {
    vec3 N = normalize(vNormal);
    vec3 V = normalize(uCameraPos - vWorldPos);
    if (!gl_FrontFacing) N = -N;

    // Warm 2700K cozy desk lamp key light + cool aurora overhead fill light
    vec3 warmKeyDir = normalize(vec3(-0.7, 0.9, -0.4) - vWorldPos);
    vec3 coolFillDir = normalize(vec3(0.8, 1.2, 0.5));

    float diffWarm = max(dot(N, warmKeyDir), 0.0);
    float diffCool = max(dot(N, coolFillDir), 0.0);

    vec3 H = normalize(warmKeyDir + V);
    float spec = pow(max(dot(N, H), 0.0), 32.0);

    // Crisp Quest / Vision-Pro-style Fresnel holographic silhouette rim
    float ndv = clamp(dot(N, V), 0.0, 1.0);
    float fresnel = pow(1.0 - ndv, 2.35);

    vec3 lit = uBaseColor * (0.34 + diffWarm * 0.62 * vec3(1.0, 0.90, 0.78) + diffCool * 0.32 * vec3(0.75, 0.85, 1.0));
    lit += vec3(1.0, 0.96, 0.92) * spec * 0.34;
    lit += uRimColor * fresnel * (0.78 + uEmissive * 0.55);
    lit += uBaseColor * uEmissive * 0.55;

    float outAlpha = clamp(uAlpha * (0.76 + 0.24 * fresnel) + uEmissive * 0.12, 0.0, 0.98);
    fragColor = vec4(lit, outAlpha);
}
"""

    // =========================================================================
    // 6. CURVED FLOATING SCREEN WITH SDF ROUNDED CORNERS & PINCH-GRAB BORDER
    // =========================================================================
    const val SCREEN_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
}
"""

    private const val SCREEN_FRAGMENT_BODY = """
in vec2 vUv;
out vec4 fragColor;

uniform float uTime;
uniform float uAspect;
uniform float uCornerRadius;
uniform float uBorderThickness;
uniform float uGlowIntensity;
uniform float uBorderHighlight; // 0 = normal, 0.6 = hand hovering edge, 1.0 = actively pinched & moving
uniform float uUnfoldAlpha;     // 0..1 smooth holographic unfold reveal
uniform int uBorderStyle;       // 0 = Prism Aurora, 1 = Gris Foncé, 2 = Titane Brossé, 3 = Ambre Cosy, 4 = Sans Bordure
uniform int uHasStream;
uniform int uMonitorIndex;
uniform vec3 uColorPrimary;
uniform vec3 uColorSecondary;
uniform vec3 uColorTertiary;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

vec3 renderCalibrationFeed(vec2 uv, float t, int monIdx) {
    vec3 bg = vec3(0.045, 0.042, 0.088);

    float sheen = smoothstep(0.0, 1.0, 1.0 - abs(uv.x * 0.8 + uv.y * 0.6 - 0.72));
    bg += mix(uColorPrimary, uColorTertiary, uv.x) * sheen * 0.09;

    vec2 g = abs(fract(uv * vec2(32.0, 18.0) - 0.5) - 0.5);
    float gridLine = smoothstep(0.46, 0.50, max(g.x, g.y));
    bg += vec3(0.16, 0.14, 0.28) * gridLine * 0.35;

    if (uv.y < 0.095) {
        bg = mix(bg, vec3(0.09, 0.08, 0.16), 0.88);
        vec2 dotC = vec2(0.045, 0.048);
        float d1 = length((uv - dotC) * vec2(uAspect, 1.0));
        float d2 = length((uv - (dotC + vec2(0.028, 0.0))) * vec2(uAspect, 1.0));
        float d3 = length((uv - (dotC + vec2(0.056, 0.0))) * vec2(uAspect, 1.0));
        bg = mix(bg, uColorSecondary, smoothstep(0.015, 0.011, d1));
        bg = mix(bg, uColorPrimary,   smoothstep(0.015, 0.011, d2));
        bg = mix(bg, uColorTertiary,  smoothstep(0.015, 0.011, d3));
    }

    float sweepX = fract(t * 0.45 + float(monIdx) * 0.33);
    float barDist = abs(uv.x - sweepX);
    float motionBar = exp(-barDist * 38.0) * smoothstep(0.12, 0.16, uv.y) * smoothstep(0.88, 0.84, uv.y);
    vec3 barCol = mix(uColorTertiary, uColorSecondary, 0.5 + 0.5 * sin(t * 2.0 + float(monIdx)));
    bg += barCol * motionBar * 0.55;

    vec2 pCard1 = (uv - vec2(0.28, 0.50)) * vec2(uAspect, 1.0);
    float c1 = sdRoundedBox(pCard1, vec2(0.36, 0.28), 0.05);
    if (c1 < 0.0) {
        bg = mix(bg, vec3(0.095, 0.082, 0.175), 0.85);
        float waveY = 0.50 + 0.11 * sin(uv.x * 26.0 + t * 4.5 + float(monIdx) * 2.0);
        float waveLine = exp(-abs(uv.y - waveY) * 85.0);
        bg += mix(uColorPrimary, uColorSecondary, uv.x * 2.0) * waveLine * 0.95;
    }
    bg += mix(uColorPrimary, uColorTertiary, uv.y) * exp(-abs(c1) * 90.0) * 0.55;

    vec2 pCard2 = (uv - vec2(0.73, 0.50)) * vec2(uAspect, 1.0);
    float c2 = sdRoundedBox(pCard2, vec2(0.36, 0.28), 0.05);
    if (c2 < 0.0) {
        bg = mix(bg, vec3(0.085, 0.085, 0.165), 0.85);
        float strip  = smoothstep(0.36, 0.37, uv.y) * smoothstep(0.45, 0.44, uv.y);
        float strip2 = smoothstep(0.51, 0.52, uv.y) * smoothstep(0.60, 0.59, uv.y);
        float strip3 = smoothstep(0.66, 0.67, uv.y) * smoothstep(0.74, 0.73, uv.y);
        float xMask  = smoothstep(0.56, 0.58, uv.x) * smoothstep(0.90, 0.88, uv.x);
        bg = mix(bg, uColorPrimary,   strip  * xMask * 0.85);
        bg = mix(bg, uColorSecondary, strip2 * xMask * 0.85);
        bg = mix(bg, uColorTertiary,  strip3 * xMask * 0.85);
    }
    bg += mix(uColorSecondary, uColorTertiary, uv.x) * exp(-abs(c2) * 90.0) * 0.55;

    if (monIdx == 0) {
        vec2 cDist = abs((uv - vec2(0.5, 0.5)) * vec2(uAspect, 1.0));
        float ring = abs(length(cDist) - 0.065);
        float ringGlow = exp(-ring * 140.0);
        bg += vec3(0.95, 0.96, 1.0) * ringGlow * 0.7;
    }

    return bg;
}

void main() {
    float pad = 0.075;
    vec2 contentUv = (vUv - vec2(pad)) / (1.0 - 2.0 * pad);

    vec2 p = (contentUv - vec2(0.5)) * vec2(uAspect, 1.0);
    vec2 halfSize = vec2(uAspect * 0.5, 0.5);
    float radius = clamp(uCornerRadius, 0.015, 0.24);
    float d = sdRoundedBox(p, halfSize, radius);

    float angle = atan(p.y, p.x);
    float phase = angle * 1.0 + uTime * 1.45 + float(uMonitorIndex) * 1.8;
    float m1 = 0.5 + 0.5 * sin(phase);
    float m2 = 0.5 + 0.5 * sin(phase + 2.09439);
    float m3 = 0.5 + 0.5 * sin(phase + 4.18879);
    vec3 prismColor = normalize(
        uColorPrimary * (0.35 + m1) +
        uColorSecondary * (0.35 + m2) +
        uColorTertiary * (0.35 + m3)
    ) * 1.25;

    // Tactile pinch-grab highlight shifts ANY border style toward luminous cyan-white when pinched!
    vec3 grabTint = vec3(0.45, 0.95, 1.0);

    vec3 screenContent;
    if (uHasStream == 1) {
        screenContent = sampleStreamColor(clamp(contentUv, 0.0, 1.0));
    } else {
        screenContent = renderCalibrationFeed(clamp(contentUv, 0.0, 1.0), uTime, uMonitorIndex);
    }

    float glassSpec = pow(max(0.0, 1.0 - length(contentUv - vec2(0.22, 0.14)) * 1.35), 3.0);
    screenContent += vec3(0.85, 0.90, 1.0) * glassSpec * 0.045;

    // Adapt border geometry & material styling per user-selected ScreenBorderStyle
    float styleThickMult = (uBorderStyle == 4) ? 0.22 : 1.0;
    float activeBorderThick = uBorderThickness * styleThickMult * (1.0 + uBorderHighlight * 0.35);
    float innerEdge = -activeBorderThick;
    float outerEdge = 0.005;

    float contentMask = 1.0 - smoothstep(innerEdge - 0.0035, innerEdge + 0.0035, d);
    float bezelBand = smoothstep(innerEdge - 0.0035, innerEdge + 0.0035, d) * (1.0 - smoothstep(outerEdge - 0.0035, outerEdge + 0.0045, d));

    float innerHairline = exp(-abs(d - innerEdge) * 240.0) * 0.85;
    float outerHairline = exp(-abs(d - outerEdge) * 185.0) * (1.05 + uBorderHighlight * 0.85);

    vec3 bezelFill = vec3(0.11, 0.115, 0.135);
    vec3 rimHighlightCol = vec3(0.32, 0.34, 0.38);
    vec3 glowTint = prismColor;
    float glowScale = uGlowIntensity;

    if (uBorderStyle == 0) {
        // 0: Prisme Aurora (Animated Violet / Crimson / Cobalt neon)
        float glint = pow(max(0.0, sin(angle * 2.0 - uTime * 2.2 + float(uMonitorIndex))), 10.0);
        rimHighlightCol = prismColor + vec3(0.95, 0.94, 1.0) * (glint * 0.72);
        bezelFill = mix(vec3(0.08, 0.06, 0.15), rimHighlightCol, 0.52);
        glowTint = prismColor;
    } else if (uBorderStyle == 1) {
        // 1: Gris Foncé (Clean Matte Dark Charcoal Hardware Bezel — understated & distraction-free)
        float subtleBevel = 0.5 + 0.5 * sin(angle * 1.0 + 0.7);
        bezelFill = mix(vec3(0.095, 0.100, 0.112), vec3(0.145, 0.152, 0.168), subtleBevel);
        rimHighlightCol = vec3(0.26, 0.28, 0.32);
        glowTint = vec3(0.12, 0.13, 0.16);
        glowScale = uGlowIntensity * 0.12;
    } else if (uBorderStyle == 2) {
        // 2: Titane Brossé (Brushed Silver-Slate Anodized Aluminum Frame)
        float brushSheen = 0.5 + 0.5 * sin(angle * 2.0 + 0.4);
        float metalGlint = pow(max(0.0, sin(angle * 2.0 - 0.6)), 8.0);
        bezelFill = mix(vec3(0.28, 0.30, 0.34), vec3(0.56, 0.59, 0.64), brushSheen) + vec3(0.20) * metalGlint;
        rimHighlightCol = vec3(0.76, 0.80, 0.86);
        glowTint = vec3(0.45, 0.50, 0.58);
        glowScale = uGlowIntensity * 0.22;
    } else if (uBorderStyle == 3) {
        // 3: Ambre Cosy (Warm Brushed Brass & 2700K Ambient Rim)
        float brassSheen = 0.5 + 0.5 * sin(angle * 2.0 - 0.5);
        bezelFill = mix(vec3(0.30, 0.20, 0.10), vec3(0.68, 0.48, 0.22), brassSheen);
        rimHighlightCol = vec3(1.00, 0.78, 0.44);
        glowTint = vec3(1.00, 0.68, 0.32);
        glowScale = uGlowIntensity * 0.42;
    } else {
        // 4: Sans Bordure (Ultra-thin Frameless Smoked Glass)
        bezelFill = vec3(0.12, 0.13, 0.16);
        rimHighlightCol = vec3(0.52, 0.56, 0.65);
        glowTint = vec3(0.22, 0.26, 0.34);
        glowScale = uGlowIntensity * 0.08;
    }

    // Apply tactile hand-hover / pinch-grab cyan glow cleanly on top of any border style
    if (uBorderHighlight > 0.01) {
        bezelFill = mix(bezelFill, grabTint * 0.95, uBorderHighlight * 0.58);
        rimHighlightCol = mix(rimHighlightCol, grabTint * 1.45, uBorderHighlight * 0.80);
        glowTint = mix(glowTint, grabTint * 1.35, uBorderHighlight * 0.85);
        glowScale = max(glowScale, uBorderHighlight * 1.10);
    }

    float outerGlow = exp(-max(0.0, d) * 24.0) * smoothstep(-0.01, 0.005, d) * glowScale;
    float softHalo  = exp(-max(0.0, d) * 9.5) * smoothstep(-0.005, 0.01, d) * glowScale * 0.35;

    vec3 color = vec3(0.0);
    color += screenContent * contentMask;
    color += bezelFill * bezelBand;
    color += rimHighlightCol * (innerHairline * 0.55 + outerHairline * 0.75) * (0.42 + 0.58 * clamp(glowScale + 0.35, 0.0, 1.4));
    color += glowTint * (outerGlow * 0.70 + softHalo);

    // Subtle glassmorphic sheen + holographic unfold reveal edge
    float sweepBand = exp(-abs(contentUv.x + contentUv.y * 0.35 - (0.35 + 0.65 * uUnfoldAlpha)) * 14.0) * (1.0 - uUnfoldAlpha) * 1.8;
    color += prismColor * sweepBand * contentMask;

    float alpha = clamp(contentMask + bezelBand + outerGlow * 0.85 + softHalo, 0.0, 1.0) * clamp(uUnfoldAlpha, 0.0, 1.0);
    if (alpha < 0.005) discard;

    fragColor = vec4(color, alpha);
}
"""

    const val SCREEN_FRAGMENT_SHADER_2D = """#version 300 es
precision highp float;
uniform sampler2D uTexture;
vec3 sampleStreamColor(vec2 uv) {
    return texture(uTexture, uv).rgb;
}
""" + SCREEN_FRAGMENT_BODY

    const val SCREEN_FRAGMENT_SHADER_OES = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uOesTexture;
vec3 sampleStreamColor(vec2 uv) {
    return texture(uOesTexture, uv).rgb;
}
""" + SCREEN_FRAGMENT_BODY

    // =========================================================================
    // 7. STEREOSCOPIC CARDBOARD LENS BARREL DISTORTION PASS
    // =========================================================================
    const val DISTORTION_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

    const val DISTORTION_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uEyeTexture;
uniform float uK1;
uniform float uK2;
uniform int uStereoMode;

void main() {
    if (uStereoMode == 0) {
        fragColor = texture(uEyeTexture, vUv);
        return;
    }

    bool isRight = vUv.x >= 0.5;
    vec2 localUv = vec2(isRight ? (vUv.x - 0.5) * 2.0 : vUv.x * 2.0, vUv.y);
    vec2 p = localUv * 2.0 - 1.0;
    float r2 = dot(p, p);
    float r4 = r2 * r2;

    float warp = 1.0 + uK1 * r2 + uK2 * r4;
    vec2 warped = p * warp;
    vec2 sampleLocal = warped * 0.5 + 0.5;

    if (abs(vUv.x - 0.5) < 0.0014) {
        fragColor = vec4(0.18, 0.14, 0.30, 1.0);
        return;
    }

    if (sampleLocal.x < 0.0 || sampleLocal.x > 1.0 || sampleLocal.y < 0.0 || sampleLocal.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec2 finalUv = vec2(
        isRight ? 0.5 + sampleLocal.x * 0.5 : sampleLocal.x * 0.5,
        sampleLocal.y
    );

    vec3 col = texture(uEyeTexture, finalUv).rgb;
    float vig = 1.0 - smoothstep(0.86, 1.06, length(warped));
    fragColor = vec4(col * vig, 1.0);
}
"""

    // =========================================================================
    // 8. VOLUMETRIC WINDOW GOD-RAYS & LAMP LIGHT SHAFTS SHADER
    // =========================================================================
    const val VOLUMETRIC_RAYS_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uVpMatrix;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = uVpMatrix * vec4(aPosition, 1.0);
}
"""

    const val VOLUMETRIC_RAYS_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform float uTime;
uniform float uWarmth;
uniform int uLightingPreset;
uniform vec3 uColorPrimary;
uniform vec3 uColorTertiary;

void main() {
    // Soft bell curve horizontally + smooth top-to-bottom atmospheric fade
    float horizFade = sin(clamp(vUv.x, 0.0, 1.0) * 3.14159265);
    horizFade = pow(horizFade, 1.75);
    float vertFade = smoothstep(0.0, 0.16, vUv.y) * pow(1.0 - vUv.y, 1.35);

    // Subtle animated volumetric ray striations
    float streaks = 0.72 + 0.28 * sin(vUv.x * 16.0 + uTime * 0.45) * cos(vUv.y * 5.0 - uTime * 0.30);

    vec3 rayCol = vec3(1.0, 0.80, 0.54);
    float intensity = 0.11 * (0.55 + 0.55 * uWarmth);

    if (uLightingPreset == 1) {
        rayCol = mix(uColorPrimary, uColorTertiary, vUv.x);
        intensity = 0.14;
    } else if (uLightingPreset == 2) {
        rayCol = mix(uColorTertiary, vec3(0.42, 0.60, 1.0), 0.5);
        intensity = 0.055;
    } else if (uLightingPreset == 3) {
        rayCol = vec3(1.0, 0.66, 0.30);
        intensity = 0.19;
    }

    float alpha = horizFade * vertFade * streaks * intensity;
    if (alpha < 0.002) discard;
    fragColor = vec4(rayCol * alpha, alpha);
}
"""

    // =========================================================================
    // 9. FLOATING SPATIAL GLASS WIDGET SHADER (SDF PILL + SPECULAR + UNFOLD)
    // =========================================================================
    const val WIDGET_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
}
"""

    const val WIDGET_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTexture;
uniform float uTime;
uniform float uAspect;
uniform float uHighlight;   // 0..1 hover / grab glow
uniform float uUnfoldAlpha; // 0..1 spring unfold reveal
uniform vec3 uColorPrimary;
uniform vec3 uColorTertiary;

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

void main() {
    float pad = 0.055;
    vec2 uv = (vUv - vec2(pad)) / (1.0 - 2.0 * pad);
    vec2 p = (uv - vec2(0.5)) * vec2(uAspect, 1.0);
    float d = sdRoundBox(p, vec2(uAspect * 0.5, 0.5), 0.13);

    float inside = 1.0 - smoothstep(-0.008, 0.004, d);
    float rim = exp(-abs(d) * 95.0);
    float outerHalo = exp(-max(0.0, d) * 18.0) * smoothstep(-0.01, 0.01, d);

    vec3 texCol = texture(uTexture, clamp(uv, 0.0, 1.0)).rgb;

    // Animated frosted-glass light sheen sweeping gently across spatial widgets
    float sheen = pow(max(0.0, 1.0 - abs(uv.x * 0.7 + uv.y * 0.5 - (0.45 + 0.18 * sin(uTime * 0.7))) * 2.1), 4.0);
    texCol += vec3(0.82, 0.90, 1.0) * sheen * 0.075;

    vec3 rimCol = mix(
        mix(uColorPrimary, uColorTertiary, 0.5 + 0.5 * sin(uTime * 1.1 + uv.x * 3.0)),
        vec3(0.32, 0.96, 1.0),
        0.35 + uHighlight * 0.65
    );

    vec3 col = texCol * inside
             + rimCol * rim * (0.58 + uHighlight * 0.95)
             + rimCol * outerHalo * (0.28 + uHighlight * 0.65);

    float alpha = clamp(inside * 0.94 + rim * 0.85 + outerHalo * (0.35 + uHighlight * 0.45), 0.0, 1.0) * clamp(uUnfoldAlpha, 0.0, 1.0);
    if (alpha < 0.006) discard;
    fragColor = vec4(col, alpha);
}
"""
}
