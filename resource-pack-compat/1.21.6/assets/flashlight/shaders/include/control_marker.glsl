bool flControlTexel(vec4 texel) {
    vec4 bytes = round(texel * 255.0);
    return bytes.r >= 11.0 && bytes.r <= 14.0 && bytes.gba == vec3(49.0, 197.0, 1.0);
}
