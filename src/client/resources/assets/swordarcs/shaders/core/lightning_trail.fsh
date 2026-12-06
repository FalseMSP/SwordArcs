#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

float hash11(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

// 1D value noise, smooth, range 0..1
float vnoise(float x) {
    float i = floor(x);
    float f = fract(x);
    f = f * f * (3.0 - 2.0 * f);
    return mix(hash11(i), hash11(i + 1.0), f);
}

void main() {
    float along  = texCoord0.x;
    float across = texCoord0.y * 2.0 - 1.0;   // -1 .. 1, 0 = ribbon centre

    // The bright filament wanders across the ribbon (two noise octaves), like a real arc.
    float wander = (vnoise(along * 9.0)  - 0.5) * 0.90
                 + (vnoise(along * 31.0) - 0.5) * 0.35;
    float d = abs(across - wander);

    float core = exp(-d * d * 60.0);          // thin white-hot filament
    float halo = exp(-d * d * 6.0);           // soft coloured glow around it

    // Side branches: short spikes that appear where a slow noise peaks.
    float branchMask = smoothstep(0.72, 0.95, vnoise(along * 5.0 + 7.0));
    float branchDir  = (vnoise(along * 5.0 + 19.0) > 0.5) ? 1.0 : -1.0;
    float branch     = branchMask * exp(-pow(abs(across - branchDir * 0.55 * branchMask), 2.0) * 90.0) * 0.8;

    float flicker = 0.70 + 0.30 * vnoise(along * 47.0 + 3.0);

    float intensity = clamp((core + 0.55 * halo + branch) * flicker, 0.0, 1.0);
    vec3 colour = mix(vertexColor.rgb, vec3(1.0), clamp(core + branch * 0.6, 0.0, 1.0));

    float alpha = intensity * vertexColor.a;
    if (alpha < 0.01) {
        discard;
    }
    fragColor = vec4(colour, alpha);
}
