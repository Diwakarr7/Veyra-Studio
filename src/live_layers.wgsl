
struct Out { @builtin(position) pos:vec4<f32>, @location(0) uv:vec2<f32> };
struct Transform { x:vec4<f32>, y:vec4<f32>, style:vec4<f32> };
@group(0) @binding(5) var<uniform> transform:Transform;
@vertex fn vs(@builtin(vertex_index) i:u32)->Out {
 var corners=array<vec2<f32>,6>(vec2<f32>(-1.0,-1.0),vec2<f32>(1.0,-1.0),vec2<f32>(-1.0,1.0),vec2<f32>(-1.0,1.0),vec2<f32>(1.0,-1.0),vec2<f32>(1.0,1.0));
 let p=corners[i];
 var o:Out; o.pos=vec4<f32>(dot(transform.x.xyz,vec3<f32>(p,1.0)),dot(transform.y.xyz,vec3<f32>(p,1.0)),0.0,1.0);
 o.uv=p*0.5+0.5;return o;
}
@group(0) @binding(0) var yt:texture_2d<f32>;
@group(0) @binding(1) var ut:texture_2d<f32>;
@group(0) @binding(2) var vt:texture_2d<f32>;
@group(0) @binding(3) var smp:sampler;
@group(0) @binding(4) var<uniform> params:vec4<u32>;
@fragment fn fs(i:Out)->@location(0) vec4<f32>{
 var uv=i.uv;
 switch params.x {case 90u:{uv=vec2<f32>(i.uv.y,1.0-i.uv.x);}case 180u:{uv=1.0-i.uv;}case 270u:{uv=vec2<f32>(1.0-i.uv.y,i.uv.x);}default:{}}
 var y=textureSample(yt,smp,uv).r;
 var u=textureSample(ut,smp,uv).r-128.0/255.0;
 var v=textureSample(vt,smp,uv).r-128.0/255.0;
 if params.z!=1u {y=(y-16.0/255.0)*255.0/219.0;u=u*255.0/224.0;v=v*255.0/224.0;}
 var kr=0.2126;var kb=0.0722;
 if params.y==2u||params.y==4u{kr=0.299;kb=0.114;}else if params.y==6u{kr=0.2627;kb=0.0593;}
 let kg=1.0-kr-kb;
 var rgb=clamp(vec3<f32>(y+2.0*(1.0-kr)*v,y-2.0*kb*(1.0-kb)/kg*u-2.0*kr*(1.0-kr)/kg*v,y+2.0*(1.0-kb)*u),vec3<f32>(0.0),vec3<f32>(1.0));
 if params.w==1u{rgb=select(rgb/12.92,pow((rgb+0.055)/1.055,vec3<f32>(2.4)),rgb>vec3<f32>(0.04045));}
 return vec4<f32>(rgb,transform.style.x);
}