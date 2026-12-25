precision highp float;

uniform sampler2D uSampler;
uniform sampler2D uObject;
uniform float uAlpha;

varying vec2 vTextureCoord;
varying vec2 vTextureObjectCoord;

// Android bitna slika ima barvo že pomnoženo s prosojnostjo (premultiplied), zato seštevek in ne mix()
void main() {
  vec4 base = texture2D(uSampler, vTextureCoord);
  vec4 obj = texture2D(uObject, vTextureObjectCoord) * uAlpha;
  vec2 inside = step(vec2(0.0), vTextureObjectCoord) * step(vTextureObjectCoord, vec2(1.0));
  obj *= inside.x * inside.y;
  gl_FragColor = vec4(base.rgb * (1.0 - obj.a) + obj.rgb, 1.0);
}
