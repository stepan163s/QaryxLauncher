precision highp float;
varying vec2 v_uv;
uniform sampler2D u_prevPassTexture;
uniform vec2 u_step;
uniform vec2 u_weights;
uniform int u_smoothControl;
void main() {
    if (u_smoothControl == 1) {
        // Bilinear sampling combines adjacent Gaussian taps in one texture read.
        vec2 nearTap = u_step * 1.3846153846;
        vec2 farTap = u_step * 3.2307692308;
        gl_FragColor = texture2D(u_prevPassTexture, v_uv) * 0.2270270270
            + (texture2D(u_prevPassTexture, v_uv + nearTap)
               + texture2D(u_prevPassTexture, v_uv - nearTap)) * 0.3162162162
            + (texture2D(u_prevPassTexture, v_uv + farTap)
               + texture2D(u_prevPassTexture, v_uv - farTap)) * 0.0702702703;
        return;
    }
    vec4 center = texture2D(u_prevPassTexture, v_uv) * u_weights.x;
    gl_FragColor = center + texture2D(u_prevPassTexture, v_uv + u_step) * u_weights.y
                          + texture2D(u_prevPassTexture, v_uv - u_step) * u_weights.y;
}
