struct Params { x:vec4<f32>, y:vec4<f32>, style:vec4<f32> };
@group(0) @binding(0) var image:texture_2d<f32>;
@group(0) @binding(1) var smp:sampler;
@group(0) @binding(2) var<uniform> params:Params;
struct Out { @builtin(position) pos:vec4<f32>, @location(0) uv:vec2<f32> };
@vertex fn vs(@builtin(vertex_index) i:u32)->Out {
 var corners=array<vec2<f32>,6>(vec2<f32>(-1.0,-1.0),vec2<f32>(1.0,-1.0),vec2<f32>(-1.0,1.0),vec2<f32>(-1.0,1.0),vec2<f32>(1.0,-1.0),vec2<f32>(1.0,1.0));
 let p=corners[i];
 var o:Out;
 o.pos=vec4<f32>(dot(params.x.xyz,vec3<f32>(p,1.0)),dot(params.y.xyz,vec3<f32>(p,1.0)),0.0,1.0);
 o.uv=p*0.5+0.5;
 return o;
}
@fragment fn fs(i:Out)->@location(0) vec4<f32>{
 let rgba=textureSample(image,smp,i.uv);
 return vec4<f32>(rgba.rgb,rgba.a*params.style.x);
}
