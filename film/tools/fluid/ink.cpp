// Ink in water: a real three-dimensional flow (MAC grid, MacCormack advection with reflection, multigrid pressure, ink heavier than water),
// carrying tens of millions of grains of ink that are never mixed by the arithmetic; every picture is a volume of these grains, lit and looked through.
//   g++ -O3 -march=native -ffast-math -fopenmp ink.cpp -o ink && ./ink key=value ...
// Writes <out>/%04d.pgm, two pictures on top of each other: above the ink one looks through (optical depth, coded), below the light it throws back.
#include "still.h"
#include <immintrin.h>
#include <omp.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <vector>
#include <string>
#include <map>
#include <algorithm>
#include <chrono>
using namespace std; typedef __m512 V; typedef vector<float> F;
static map<string,string> A; static double num(const char*k,double d){auto i=A.find(k);return i==A.end()?d:atof(i->second.c_str());} static string str(const char*k,string d){auto i=A.find(k);return i==A.end()?d:i->second;}
static double now(){return chrono::duration<double>(chrono::steady_clock::now().time_since_epoch()).count();}
static inline float sm(float a,float b,float x){x=(x-a)/(b-a);x=x<0?0:x>1?1:x;return x*x*(3-2*x);}
static inline uint32_t h32(uint32_t x){x^=x>>16;x*=0x7feb352dU;x^=x>>15;x*=0x846ca68bU;x^=x>>16;return x;}
static inline float rnd(uint32_t a,uint32_t s){return h32(a*0x9E3779B9u+s*0x85EBCA6Bu+17)*(1.f/4294967296.f);}
// value noise in 3D, -1..1
static float vn(float x,float y,float z,uint32_t s){int i=floorf(x),j=floorf(y),k=floorf(z);float u=x-i,v=y-j,w=z-k;u=u*u*(3-2*u);v=v*v*(3-2*v);w=w*w*(3-2*w);auto h=[&](int a,int b,int c){return h32(h32(h32(a+s)*31u+b)*37u+c)*(2.f/4294967296.f)-1;};
  auto l=[](float a,float b,float t){return a+(b-a)*t;};return l(l(l(h(i,j,k),h(i+1,j,k),u),l(h(i,j+1,k),h(i+1,j+1,k),u),v),l(l(h(i,j,k+1),h(i+1,j,k+1),u),l(h(i,j+1,k+1),h(i+1,j+1,k+1),u),v),w);}

int NX,NY,NZ; float hh; float LX,LY,LZ; size_t N;
#define ID(i,j,k) ((size_t)(i)+(size_t)NX*((j)+(size_t)NY*(k)))
static inline V tri(const float*f,V x,V y,V z,V*mn=nullptr,V*mx=nullptr){
  const V zero=_mm512_setzero_ps(); x=_mm512_min_ps(_mm512_max_ps(x,zero),_mm512_set1_ps(NX-1.002f)); y=_mm512_min_ps(_mm512_max_ps(y,zero),_mm512_set1_ps(NY-1.002f)); z=_mm512_min_ps(_mm512_max_ps(z,zero),_mm512_set1_ps(NZ-1.002f));
  __m512i i=_mm512_cvttps_epi32(x),j=_mm512_cvttps_epi32(y),k=_mm512_cvttps_epi32(z); V a=_mm512_sub_ps(x,_mm512_cvtepi32_ps(i)),b=_mm512_sub_ps(y,_mm512_cvtepi32_ps(j)),c=_mm512_sub_ps(z,_mm512_cvtepi32_ps(k));
  __m512i o=_mm512_add_epi32(i,_mm512_mullo_epi32(_mm512_set1_epi32(NX),_mm512_add_epi32(j,_mm512_mullo_epi32(_mm512_set1_epi32(NY),k))));
  V g[8]; for(int q=0;q<8;q++) g[q]=_mm512_i32gather_ps(o,f+(q&1)+(q&2?NX:0)+(q&4?(size_t)NX*NY:0),4);
  if(mn){V l=g[0],h=g[0];for(int q=1;q<8;q++){l=_mm512_min_ps(l,g[q]);h=_mm512_max_ps(h,g[q]);}*mn=l;*mx=h;}
  for(int q=0;q<4;q++) g[q]=_mm512_fmadd_ps(a,_mm512_sub_ps(g[2*q+1],g[2*q]),g[2*q]); g[0]=_mm512_fmadd_ps(b,_mm512_sub_ps(g[1],g[0]),g[0]); g[1]=_mm512_fmadd_ps(b,_mm512_sub_ps(g[3],g[2]),g[2]); return _mm512_fmadd_ps(c,_mm512_sub_ps(g[1],g[0]),g[0]); }
static inline V S1(float x){return _mm512_set1_ps(x);}
struct Vel{F u,v,w; void init(){u.assign(N,0);v.assign(N,0);w.assign(N,0);}};
// velocity at a point in grid coordinates (cells)
static inline void at(const Vel&q,V x,V y,V z,V&a,V&b,V&c){const V h=S1(.5f);V x5=_mm512_sub_ps(x,h),y5=_mm512_sub_ps(y,h),z5=_mm512_sub_ps(z,h);a=tri(q.u.data(),x,y5,z5);b=tri(q.v.data(),x5,y,z5);c=tri(q.w.data(),x5,y5,z);}
// where the water of every cell came from and where it goes within dt (cells), kept for the three components
static F Bx,By,Bz,Fx,Fy,Fz;
static void paths(const Vel&q,float dt){if(Bx.empty())for(F*f:{&Bx,&By,&Bz,&Fx,&Fy,&Fz})f->assign(N,0);const V lane=_mm512_set_ps(15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0);
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i+=16){V x=_mm512_add_ps(S1(i+.5f),lane),y=S1(j+.5f),z=S1(k+.5f),a,b,d,a2,b2,d2;at(q,x,y,z,a,b,d);size_t o=ID(i,j,k);V h=S1(-.5f*dt),f=S1(-dt);
    at(q,_mm512_fmadd_ps(a,h,x),_mm512_fmadd_ps(b,h,y),_mm512_fmadd_ps(d,h,z),a2,b2,d2);_mm512_storeu_ps(&Bx[o],_mm512_mul_ps(a2,f));_mm512_storeu_ps(&By[o],_mm512_mul_ps(b2,f));_mm512_storeu_ps(&Bz[o],_mm512_mul_ps(d2,f));h=S1(.5f*dt);f=S1(dt);
    at(q,_mm512_fmadd_ps(a,h,x),_mm512_fmadd_ps(b,h,y),_mm512_fmadd_ps(d,h,z),a2,b2,d2);_mm512_storeu_ps(&Fx[o],_mm512_mul_ps(a2,f));_mm512_storeu_ps(&Fy[o],_mm512_mul_ps(b2,f));_mm512_storeu_ps(&Fz[o],_mm512_mul_ps(d2,f));}}
// one component carried along these paths: MacCormack, held within what was there
static void carry(const F&f,F&out,F&t1,int c){
  const V lane=_mm512_set_ps(15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0),hf=S1(.5f);const size_t st=c==0?1:c==1?(size_t)NX:(size_t)NX*NY;
  for(int pass=0;pass<2;pass++){const float*src=pass?t1.data():f.data();
    #pragma omp parallel for schedule(dynamic,2)
    for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i+=16){size_t o=ID(i,j,k);V x=_mm512_add_ps(S1(i),lane),y=S1(j),z=S1(k);bool in=o>=st;
      auto way=[&](const F&g){V a=_mm512_loadu_ps(&g[o]);return in?_mm512_mul_ps(hf,_mm512_add_ps(a,_mm512_loadu_ps(&g[o]-st))):a;};
      V X=_mm512_add_ps(x,way(Bx)),Y=_mm512_add_ps(y,way(By)),Z=_mm512_add_ps(z,way(Bz));
      if(!pass)_mm512_storeu_ps(&t1[o],tri(src,X,Y,Z));
      else{V back=tri(src,_mm512_add_ps(x,way(Fx)),_mm512_add_ps(y,way(Fy)),_mm512_add_ps(z,way(Fz))),mn,mx,r=_mm512_fmadd_ps(hf,_mm512_sub_ps(_mm512_loadu_ps(&f[o]),back),_mm512_loadu_ps(&t1[o]));
        tri(f.data(),X,Y,Z,&mn,&mx);__mmask16 bad=_mm512_cmp_ps_mask(r,mn,_CMP_LT_OQ)|_mm512_cmp_ps_mask(r,mx,_CMP_GT_OQ);r=_mm512_mask_loadu_ps(r,bad,&t1[o]);_mm512_storeu_ps(&out[o],r);}}}
}
// ---- pressure: multigrid, zero outside -------------------------------------------------
struct Lev{int x,y,z;float h2;F p,b,t;size_t id(int i,int j,int k)const{return (i+1)+(size_t)(x+2)*((j+1)+(size_t)(y+2)*(k+1));}};
static vector<Lev> L;
// nothing pushes at the walls: the value there is zero, on every level at the same place
static void walls(Lev&l){size_t sx=l.x+2,sxy=sx*(l.y+2);float*p=l.p.data();for(int k=0;k<l.z;k++)for(int j=0;j<l.y;j++){size_t a=l.id(0,j,k),b=l.id(l.x-1,j,k);p[a-1]=-p[a];p[b+1]=-p[b];}
  for(int k=0;k<l.z;k++){size_t a=l.id(-1,0,k),b=l.id(-1,l.y-1,k);for(size_t i=0;i<sx;i++){p[a-sx+i]=-p[a+i];p[b+sx+i]=-p[b+i];}}
  size_t a=0,b=sxy*(l.z+1);for(size_t i=0;i<sxy;i++){p[a+i]=-p[a+sxy+i];p[b+i]=-p[b-sxy+i];}}
static void mgInit(){int x=NX,y=NY,z=NZ;float h2=1;while(true){Lev l;l.x=x;l.y=y;l.z=z;l.h2=h2;size_t n=(size_t)(x+2)*(y+2)*(z+2);l.p.assign(n,0);l.b.assign(n,0);l.t.assign(n,0);L.push_back(move(l));if(x%2||y%2||z%2||min(x,min(y,z))<=4)break;x/=2;y/=2;z/=2;h2*=4;}}
static void jac(Lev&l,int it,float om=.857f){size_t sx=l.x+2,sxy=sx*(l.y+2);for(int q=0;q<it;q++){walls(l);
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<l.z;k++)for(int j=0;j<l.y;j++){const float*p=&l.p[l.id(0,j,k)],*b=&l.b[l.id(0,j,k)];float*t=&l.t[l.id(0,j,k)];
    #pragma omp simd
    for(int i=0;i<l.x;i++)t[i]=p[i]+om*((p[i-1]+p[i+1]+p[i-sx]+p[i+sx]+p[i-sxy]+p[i+sxy]-l.h2*b[i])*(1.f/6)-p[i]);} swap(l.p,l.t);}}
static void vcycle(int n){Lev&l=L[n];if(n==(int)L.size()-1){jac(l,24);return;}jac(l,2);walls(l);Lev&c=L[n+1];size_t sx=l.x+2,sxy=sx*(l.y+2);
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<l.z;k++)for(int j=0;j<l.y;j++){const float*p=&l.p[l.id(0,j,k)],*b=&l.b[l.id(0,j,k)];float*t=&l.t[l.id(0,j,k)];
    #pragma omp simd
    for(int i=0;i<l.x;i++)t[i]=b[i]-(p[i-1]+p[i+1]+p[i-sx]+p[i+sx]+p[i-sxy]+p[i+sxy]-6*p[i])/l.h2;}
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<c.z;k++)for(int j=0;j<c.y;j++)for(int i=0;i<c.x;i++){size_t a=l.id(2*i,2*j,2*k);const float*t=l.t.data()+a;c.b[c.id(i,j,k)]=.125f*(t[0]+t[1]+t[sx]+t[sx+1]+t[sxy]+t[sxy+1]+t[sxy+sx]+t[sxy+sx+1]);}
  fill(c.p.begin(),c.p.end(),0.f);vcycle(n+1);walls(c);
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<l.z;k++)for(int j=0;j<l.y;j++){float*p=&l.p[l.id(0,j,k)];int K=k/2,J=j/2,dk=k&1?1:-1,dj=j&1?1:-1;for(int i=0;i<l.x;i++){int I=i/2,di=i&1?1:-1;
    auto P=[&](int a,int b,int d){return c.p[c.id(a,b,d)];};
    p[i]+=(27*P(I,J,K)+9*(P(I+di,J,K)+P(I,J+dj,K)+P(I,J,K+dk))+3*(P(I+di,J+dj,K)+P(I+di,J,K+dk)+P(I,J+dj,K+dk))+P(I+di,J+dj,K+dk))*(1.f/64);}}
  jac(l,2);}
static F src; // what is to come out of each cell (volume per volume and second)
static void project(Vel&q,int cycles){Lev&l=L[0];
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i++){size_t o=ID(i,j,k);float a=(i<NX-1?q.u[o+1]:q.u[o])-q.u[o],b=(j<NY-1?q.v[o+NX]:q.v[o])-q.v[o],c=(k<NZ-1?q.w[o+(size_t)NX*NY]:q.w[o])-q.w[o];l.b[l.id(i,j,k)]=a+b+c-src[o]*hh;}
  for(int c=0;c<cycles;c++)vcycle(0);walls(l);
  size_t sx=NX+2,sxy=sx*(NY+2);
  #pragma omp parallel for schedule(dynamic,2)
  for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++){const float*p=&l.p[l.id(0,j,k)];size_t o=ID(0,j,k);
    #pragma omp simd
    for(int i=0;i<NX;i++){q.u[o+i]-=p[i]-p[i-1];q.v[o+i]-=p[i]-p[i-sx];q.w[o+i]-=p[i]-p[i-sxy];}}}
// ---- the grains ------------------------------------------------------------------------
static F px,py,pz,qx,qy,qz; static vector<uint32_t> pid,qid; static size_t np=0;
static F rho; // part of ink in every cell
// counted in whole numbers: the sum is the same whatever the order of the grains, so two runs of one flow stay alike to the last bit
static void deposit(float n0){static vector<vector<int32_t>> loc;int T=omp_get_max_threads();loc.resize(T);float ih=1/hh;const float Q=524288.f;
  #pragma omp parallel
  {int me=omp_get_thread_num();vector<int32_t>&g=loc[me];g.assign(N,0);
   #pragma omp for schedule(dynamic,65536)
   for(size_t a=0;a<np;a++){float x=px[a]*ih-.5f,y=py[a]*ih-.5f,z=pz[a]*ih-.5f;int i=(int)x,j=(int)y,k=(int)z;if(!(x>=0&&y>=0&&z>=0)||i>=NX-1||j>=NY-1||k>=NZ-1)continue;x-=i;y-=j;z-=k;size_t o=ID(i,j,k),s=(size_t)NX*NY;
     float x0=(1-x)*Q,y0=1-y,z0=1-z;x*=Q;g[o]+=(int)(x0*y0*z0);g[o+1]+=(int)(x*y0*z0);g[o+NX]+=(int)(x0*y*z0);g[o+NX+1]+=(int)(x*y*z0);g[o+s]+=(int)(x0*y0*z);g[o+s+1]+=(int)(x*y0*z);g[o+s+NX]+=(int)(x0*y*z);g[o+s+NX+1]+=(int)(x*y*z);}
   #pragma omp for schedule(dynamic,16)
   for(size_t o=0;o<N;o+=4096){size_t e=min(N,o+4096);float s=1/(n0*hh*hh*hh)/Q;for(size_t q=o;q<e;q++){int64_t r=0;for(int t=0;t<T;t++)r+=loc[t][q];rho[q]=(float)r*s;}}}}
static void moveGrains(const Vel&q,float dt){V ih=S1(1/hh);float hi[3]={LX-.01f,LY-.01f,LZ-.01f};
  #pragma omp parallel for schedule(dynamic,4096)
  for(size_t a=0;a<np;a+=16){V x=_mm512_loadu_ps(&px[a]),y=_mm512_loadu_ps(&py[a]),z=_mm512_loadu_ps(&pz[a]),u,v,w,u2,v2,w2;V hs=S1(.5f*dt),fs=S1(dt);
    at(q,_mm512_mul_ps(x,ih),_mm512_mul_ps(y,ih),_mm512_mul_ps(z,ih),u,v,w);V mx=_mm512_fmadd_ps(u,hs,x),my=_mm512_fmadd_ps(v,hs,y),mz=_mm512_fmadd_ps(w,hs,z);
    at(q,_mm512_mul_ps(mx,ih),_mm512_mul_ps(my,ih),_mm512_mul_ps(mz,ih),u2,v2,w2);
    _mm512_storeu_ps(&px[a],_mm512_fmadd_ps(u2,fs,x));_mm512_storeu_ps(&py[a],_mm512_fmadd_ps(v2,fs,y));_mm512_storeu_ps(&pz[a],_mm512_fmadd_ps(w2,fs,z));}
  (void)hi;}
int main(int c,char**v){for(int i=1;i<c;i++){string s=v[i];size_t e=s.find('=');A[s.substr(0,e)]=s.substr(e+1);}
  int res=num("res",320);NX=res;NY=res*3/5;NZ=res*2/5;NX=NX/16*16;NY=NY/16*16;NZ=NZ/16*16;LX=num("LX",20);hh=LX/NX;LY=NY*hh;LZ=NZ*hh;N=(size_t)NX*NY*NZ;
  size_t cap=(size_t)(num("grains",30)*1e6);int fps=60,last=num("last",320),every=num("every",1),firstPic=num("first",0),W=num("w",1920),H=W*9/16;string out=str("out","out"),tagOut=str("tagout",""),tagIn=str("tagin",""),maskF=str("mask","");
  float ox=LX/2,oy=LY/2+num("up",0.),oz=LZ/2;       // the middle of the picture in the box
  Vel q,q2,q3;q.init();q2.init();q3.init();src.assign(N,0);rho.assign(N,0);F t1(N),light(N,1);mgInit();
  for(F*f:{&px,&py,&pz,&qx,&qy,&qz})f->assign(cap+16,-9);pid.assign(cap+16,0);qid.assign(cap+16,0);
  // the burst: R radius of the source, U its speed, how it dies away
  float R=num("R",.42),U=num("U",24),die=num("die",.16),stop=num("stop",.75),B=num("heavy",5),conf=num("conf",.25),strike=num("strike",2.6667),clear0=num("clear",4.0),Qc=num("Qc",2.2),num_sink=num("sink",3.0);
  uint32_t seed=num("seed",3);
  // jets: where the ink shoots to, how strong, how narrow
  struct J{float x,y,z,s,k;};vector<J> js;int nj=num("jets",13);for(int i=0;i<nj;i++){float a=2*M_PI*(i+.8f*rnd(i,seed))/nj,z=(rnd(i,seed+1)*2-1)*.75f,r=sqrtf(1-z*z);float s=.55f+.75f*rnd(i,seed+2);float x=cosf(a)*r,y=sinf(a)*r*.8f-.12f;s*=.75f+.65f*fabsf(x);float n=sqrtf(x*x+y*y+z*z);js.push_back({x/n,y/n,z/n,s,8.f+16*rnd(i,seed+3)});}
  js.push_back({.08f,-1,.05f,1.15f,9});
  // first the burst out of the drop; then the ink breaks out again and again farther out, every puff a mushroom of its own, till the picture is full
  auto rate=[&](float t){return t<0||t>stop?0.f:(float)(exp(-t/die)*(1-sm(stop*.5f,stop,t)));};
  struct Puff{float x,y,z,r,u,t0,d;J l[3];};vector<Puff> pf;int npf=num("puffs",18);float reach=num("reach",5.4),puffU=num("puffU",19);
  for(int i=0;i<npf;i++){auto q_=[&](int k){return rnd(i*16+k,seed+60);};Puff p;float k=(i+.5f)/npf;float a=2.39996f*i+.9f*q_(0),rr=sqrtf(.03f+.97f*k);p.x=cosf(a)*rr*reach;p.y=sinf(a)*rr*2.3f-.2f;p.z=-1.5f+2.0f*q_(1);p.r=.34f+.2f*q_(2);p.u=puffU*(.75f+.5f*q_(3));p.t0=.07f+.085f*fabsf(p.x)+.30f*k*q_(4)+(i%3==2?.45f+.35f*q_(12):0.f);p.d=.13f+.10f*q_(5);
    for(int n=0;n<3;n++){float A=6.2831853f*q_(6+n),z=-.15f+1.05f*q_(9+n),r=sqrtf(1-min(1.f,z*z));float x=cosf(A)*r+.35f*p.x/reach,y=sinf(A)*r-.1f,L=1/sqrtf(x*x+y*y+z*z);p.l[n]={x*L,y*L,z*L,.8f+.5f*q_(13+n%3),5.f+7*q_(6+n)};}pf.push_back(p);}
  // and while the name stands, new ink keeps coming up behind it: along its whole length, slowly
  int late=num("late",9);for(int i=0;i<late;i++){auto q_=[&](int k){return rnd(i*16+k,seed+90);};Puff p;int o=(i*4)%late;p.x=((o+.5f)/late*2-1)*4.9f+.4f*(q_(0)-.5f);p.y=-.5f+.9f*q_(1);p.z=-1.7f+.5f*q_(2);p.r=.42f+.12f*q_(3);p.u=9+4*q_(4);p.t0=1.36f+.95f*(i+.6f*q_(5))/late;p.d=.17f+.06f*q_(6);
    for(int n=0;n<3;n++){float A=6.2831853f*(n+q_(7+n))/3,z=.25f+.5f*q_(10+n),r=sqrtf(1-z*z);p.l[n]={cosf(A)*r,sinf(A)*r+.1f,z,.8f+.5f*q_(13+n%3),4.f+5*q_(7+n)};}pf.push_back(p);}
  auto rate2=[&](const Puff&p,float t){float a=t-p.t0;return a<0||a>p.d*4?0.f:p.u*sm(0,.05f,a)*expf(-a/p.d)*(1-sm(p.d*2.6f,p.d*4,a));};
  double vol=0;{double I=0,I2=0;for(int i=0;i<2000;i++){I+=rate(i*stop/2000)*stop/2000;for(auto&p:pf)I2+=p.r*p.r*rate2(p,i*3./2000)*3./2000;}vol=4*M_PI*(R*R*U*num("m1",.42)*I+num("m2",.40)*I2)+4./3*M_PI*R*R*R;} float n0=cap*.94/vol;fprintf(stderr,"grid %d %d %d, ink volume %.1f, %.0f grains a cell\n",NX,NY,NZ,vol,n0*hh*hh*hh);
  vector<uint8_t> tag;if(tagIn.size()){tag.assign(cap+16,0);FILE*f=fopen(tagIn.c_str(),"rb");if(f){size_t r=fread(tag.data(),1,cap,f);(void)r;fclose(f);}}
  float D=num("D",13);
  auto zoom=[&](float t){float a=num("z0",1.5),b=num("z1",1.0),e=num("z2",1.07);float k=1-expf(-t/num("zt",.35));return (a+(b-a)*k)*(1+(e-1)*sm(.8,5.3,t));};
  if(A.count("mg")){Lev&l=L[0];for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i++)l.b[l.id(i,j,k)]=(i==NX/2&&j==NY/2)?1:0;for(int c=0;c<8;c++){vcycle(0);walls(l);double r=0;size_t sx=NX+2,sxy=sx*(NY+2);for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i++){size_t o=l.id(i,j,k);const float*p=&l.p[o];double e=l.b[o]-(p[1]+p[-1]+p[sx]+p[-(long)sx]+p[sxy]+p[-(long)sxy]-6*p[0]);r+=e*e;}fprintf(stderr,"%d %g\n",c,sqrt(r));}return 0;}
  auto grain=[&](size_t a,size_t p,float X,float Y,float Z,float rad){uint32_t id=a;float r0=rad*cbrtf(rnd(id,1)),c0=2*rnd(id,2)-1,f0=6.2831853f*rnd(id,3),s0=sqrtf(1-c0*c0);px[p]=X+r0*s0*cosf(f0);py[p]=Y+r0*s0*sinf(f0);pz[p]=Z+r0*c0;pid[p]=id;};
  int dense1=num("d1",9999),dense2=num("d2",9999),dense3=num("d3",9999);double T0=now(),tr=0,ck[6]={};size_t born=min(cap,(size_t)(4./3*M_PI*R*R*R*n0));for(size_t a=0;a<born;a++)grain(a,np++,ox,oy,oz,R);float t=0;
  for(int fr=0;fr<=last;fr++){
    t=fr/(float)fps;
    // ---- a picture of the moment ----
    if(fr>=firstPic&&(fr-firstPic)%(fr>=dense1&&!(fr>=dense2&&fr<dense3)?every*2:every)==0&&out!="none"&&np>0){double a0=now();
      // light in the volume: from every side through the ink, on the grid
      deposit(n0);static F lo;int hx=NX/2,hy=NY/2,hz=NZ/2;(void)hx;(void)hy;(void)hz;
      struct Dir{float x,y,z,w;};static const Dir ds[]={{-.42f,.80f,.45f,.95f},{.55f,.35f,.76f,.22f},{-.85f,.05f,.5f,.16f},{0,.98f,-.2f,.20f},{.9f,.3f,-.3f,.16f},{-.8f,.3f,-.5f,.13f},{0,0,1,.24f},{0,-.6f,.8f,.10f}};
      float ks=num("ks",5.0);const V lane=_mm512_set_ps(15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0);
      #pragma omp parallel for schedule(dynamic,2)
      for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i+=16){V S=S1(0);size_t o=ID(i,j,k);
        bool any=false;{const float*r=&rho[o];for(int e=0;e<16;e++)if(r[e]>1e-4f)any=true;if(!any&&j>0&&j<NY-1&&k>0&&k<NZ-1)for(int e=0;e<16&&!any;e++)any=r[e-NX]>1e-4f||r[e+NX]>1e-4f||r[e-(long)NX*NY]>1e-4f||r[e+(long)NX*NY]>1e-4f;}if(!any)continue;
        for(const Dir&d:ds){V tau=S1(0);float s=.9f,st=1.0f;V X=_mm512_add_ps(S1(i),lane);int nst=d.w>.5f?20:11;float g=d.w>.5f?1.13f:1.32f;for(int n=0;n<nst;n++){tau=_mm512_fmadd_ps(tri(rho.data(),_mm512_add_ps(X,S1(d.x*s)),S1(j+d.y*s),S1(k+d.z*s)),S1(st*hh),tau);s+=st*.5f;st*=g;s+=st*.5f;}
          alignas(64) float b[16];_mm512_store_ps(b,tau);for(int e=0;e<16;e++)b[e]=d.w*(.78f*expf(-ks*b[e])+.22f*expf(-ks*.22f*b[e]));S=_mm512_add_ps(S,_mm512_load_ps(b));}
        _mm512_storeu_ps(&light[o],S);}
      // the grains sorted by the tiles of the picture they fall into
      const int TS=60;int tx=(W+TS-1)/TS,ty=(H+TS-1)/TS;int nt=tx*ty+1;float z=zoom(t),pxu=W/16.f*z;int Th=omp_get_max_threads();vector<vector<uint32_t>> cnt(Th,vector<uint32_t>(nt+1,0));static vector<uint16_t> bin;bin.resize(cap+16);
      auto proj=[&](size_t a,float&X,float&Y,float&s){s=pxu*D/(D-(pz[a]-oz));X=W/2.f+(px[a]-ox)*s;Y=H/2.f-(py[a]-oy)*s;};
      size_t chunk=np/Th+1;
      #pragma omp parallel for schedule(static,1)
      for(int th=0;th<Th;th++)for(size_t a=th*chunk;a<min(np,(th+1)*chunk);a++){float X,Y,s;proj(a,X,Y,s);int b=X>=0&&Y>=0&&X<W&&Y<H?(int)X/TS+tx*((int)Y/TS):nt-1;bin[a]=b;cnt[th][b]++;}
      vector<size_t> start(nt+1);size_t acc=0;vector<vector<size_t>> pos(Th,vector<size_t>(nt));for(int b=0;b<nt;b++){start[b]=acc;for(int th=0;th<Th;th++){pos[th][b]=acc;acc+=cnt[th][b];}}start[nt]=acc;
      #pragma omp parallel for schedule(static,1)
      for(int th=0;th<Th;th++)for(size_t a=th*chunk;a<min(np,(th+1)*chunk);a++){size_t p=pos[th][bin[a]]++;qx[p]=px[a];qy[p]=py[a];qz[p]=pz[a];qid[p]=pid[a];}
      swap(px,qx);swap(py,qy);swap(pz,qz);swap(pid,qid);
      // letters: which grains stand in them at this moment
      if(tagOut.size()&&fr==(int)num("tagat",80)){FILE*f=fopen(maskF.c_str(),"rb");int mw,mh,mm;if(!f||fscanf(f,"P5 %d %d %d",&mw,&mh,&mm)!=3)return 1;fgetc(f);vector<uint8_t> m((size_t)mw*mh);size_t r=fread(m.data(),1,m.size(),f);(void)r;fclose(f);tag.assign(cap+16,0);
        #pragma omp parallel for schedule(dynamic,65536)
        for(size_t a=0;a<np;a++){float X,Y,s;proj(a,X,Y,s);int i=X*mw/W,j=Y*mh/H;if(i>=0&&j>=0&&i<mw&&j<mh&&m[(size_t)j*mw+i]>rnd(pid[a],77)*250+2)tag[pid[a]]=1;}
        f=fopen(tagOut.c_str(),"wb");fwrite(tag.data(),1,cap,f);fclose(f);fprintf(stderr,"tags written\n");return 0;}
      // tile by tile: a small volume in the eye's own space
      const int NS=num("slices",200);float zn=oz+num("znear",4.6),zf=oz-4.2f,dz=(zn-zf)/NS;float sig=num("sig",7.0),shut=num("shutter",.5)/fps,dof=num("dof",.035),zfoc=num("zfoc",.9);float tagw=1-sm(num("tg0",.75),num("tg1",1.30),t)*(1-sm(num("tg2",2.2),num("tg3",3.2),t));
      vector<float> tau((size_t)W*H,0),lit((size_t)W*H,0),pre((size_t)W*H,0);const int KL=(zn-(oz+num("zletter",1.2)))/dz;const int P=3;
      float swift=0; // the widest way a grain can go while the shutter is open
      #pragma omp parallel for simd reduction(max:swift)
      for(size_t o=0;o<N;o++)swift=max(swift,max(fabsf(q.u[o]),fabsf(q.v[o])));swift*=.5f*shut;
      // near ink out of focus can come from the neighbours: every tile also reads the tiles around it
      #pragma omp parallel
      {const int M=TS+2*P;F vol2((size_t)M*M*(NS+1));
       #pragma omp for schedule(dynamic,1)
       for(int b=0;b<tx*ty;b++){int bx=b%tx,by=b/tx;fill(vol2.begin(),vol2.end(),0.f);float X0=bx*TS-P,Y0=by*TS-P;size_t used=0;
         for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++){int cx=bx+dx,cy=by+dy;if(cx<0||cy<0||cx>=tx||cy>=ty)continue;int bb=cx+tx*cy;for(size_t a=start[bb];a<start[bb+1];a++){
           float X,Y,s;proj(a,X,Y,s);float co=fabsf(pz[a]-oz-zfoc);co=min(24.f,max(0.f,co-.55f)*dof*pxu*.5f);
           {float far=co+swift*s+1;if(X<X0-far||Y<Y0-far||X>X0+M+far||Y>Y0+M+far)continue;}
           uint32_t id=pid[a];float wgt=1;if(tag.size()&&tag[id]){wgt=tagw;if(wgt<.004f)continue;}
           // open shutter: each grain is seen at a moment of its own; near and far ones spread to a disc
           float ih=1/hh;int i=px[a]*ih,j=py[a]*ih,k=pz[a]*ih;if(i>=0&&j>=0&&k>=0&&i<NX&&j<NY&&k<NZ){size_t o=ID(i,j,k);float w=(rnd(id,5)-.5f)*shut;X+=q.u[o]*w*s;Y-=q.v[o]*w*s;}
           if(co>.25f){float an=6.2831853f*rnd(id,6),r=sqrtf(rnd(id,7))*co;X+=cosf(an)*r;Y+=sinf(an)*r;}
           float x=X-X0-.5f,y=Y-Y0-.5f,zz=(zn-pz[a])/dz;if(x<0||y<0||zz<0||x>=M-1||y>=M-1||zz>=NS-1)continue;int I=x,J=y,K=zz;x-=I;y-=J;zz-=K;float*g=&vol2[I+(size_t)M*(J+(size_t)M*K)];used++;
           // a column of the eye is wider farther away: the same ink covers fewer pixels
           float m=wgt*s*s;float x1=x*m,x0=m-x1;float a0=x0*(1-y),a1=x1*(1-y),a2=x0*y,a3=x1*y;g[0]+=a0*(1-zz);g[1]+=a1*(1-zz);g[M]+=a2*(1-zz);g[M+1]+=a3*(1-zz);g+=(size_t)M*M;g[0]+=a0*zz;g[1]+=a1*zz;g[M]+=a2*zz;g[M+1]+=a3*zz;}}
         if(!used)continue;
         F T((size_t)M*M,1.f),Sg((size_t)M*M,0.f),tt((size_t)M*M,0.f),tf((size_t)M*M,0.f),bl((size_t)M*M);float base=1/n0; // volume of a grain; its column over a pixel
         for(int K=0;K<NS;K++){float*g=&vol2[(size_t)M*M*K];float wz=zn-(K+.5f)*dz,s=pxu*D/(D-(wz-oz));float lz=min(max(wz/hh-.5f,0.f),NZ-1.01f);int kk=lz;float fz=lz-kk;
           // a grain is a soft round, not a point: 1 2 1 both ways
           bool any=false;for(size_t e=0;e<(size_t)M*M;e++)if(g[e]>0){any=true;break;}if(!any)continue;
           for(int j=1;j<M-1;j++){
             #pragma omp simd
             for(int i=1;i<M-1;i++){size_t e=(size_t)j*M+i;bl[e]=(4*g[e]+2*(g[e-1]+g[e+1]+g[e-M]+g[e+M])+g[e-M-1]+g[e-M+1]+g[e+M-1]+g[e+M+1])*(1.f/16);}}
           for(int j=1;j<M-1;j++){float wy=(oy-(Y0+j+.5f-H/2.f)/s)/hh-.5f;wy=min(max(wy,0.f),NY-1.01f);int jj=wy;float fy=wy-jj;for(int i=1;i<M-1;i++){size_t e=(size_t)j*M+i;float d=bl[e];if(d<=0)continue;d*=base*sig;
             float wx=(ox+(X0+i+.5f-W/2.f)/s)/hh-.5f;wx=min(max(wx,0.f),NX-1.01f);int ii=wx;float fx=wx-ii;const float*l=&light[ID(ii,jj,kk)];size_t sz=(size_t)NX*NY;
             float A0=l[0]+(l[1]-l[0])*fx,A1=l[NX]+(l[NX+1]-l[NX])*fx,B0=l[sz]+(l[sz+1]-l[sz])*fx,B1=l[sz+NX]+(l[sz+NX+1]-l[sz+NX])*fx;A0+=(A1-A0)*fy;B0+=(B1-B0)*fy;A0+=(B0-A0)*fz;
             float al=1-expf(-d);Sg[e]+=T[e]*al*A0;T[e]*=1-al;tt[e]+=d;if(K<KL)tf[e]+=d;}}}
         for(int j=0;j<TS;j++)for(int i=0;i<TS;i++){int X=bx*TS+i,Y=by*TS+j;if(X>=W||Y>=H)continue;size_t e=(size_t)(j+P)*M+i+P;tau[(size_t)Y*W+X]=tt[e];lit[(size_t)Y*W+X]=Sg[e];pre[(size_t)Y*W+X]=tf[e];}}}
      if(num("still",1)>0){float gr=.28f/n0*sig*pxu*pxu;still(tau,{lit.data(),pre.data()},W,H,gr,num("still",1.2),2);}
      vector<uint8_t> im((size_t)W*H*5/2,0);
      #pragma omp parallel for
      for(size_t e=0;e<(size_t)W*H;e++){float r=(rnd(e,fr)-.5f);im[e]=(uint8_t)min(255.f,max(0.f,255*(1-expf(-.42f*tau[e]))+r+.5f));im[e+(size_t)W*H]=(uint8_t)min(255.f,max(0.f,255*sqrtf(min(1.f,lit[e]*.5f))+r+.5f));}
      #pragma omp parallel for
      for(int y=0;y<H/2;y++)for(int x=0;x<W/2;x++){size_t e=(size_t)2*y*W+2*x;float a=.25f*(pre[e]+pre[e+1]+pre[e+W]+pre[e+W+1]);im[(size_t)W*(2*H+y)+x]=(uint8_t)min(255.f,255*(1-expf(-.42f*a))+rnd(e,fr+7));}
      char nm[900];int jq=(int)num("jpg",0);
      if(jq){snprintf(nm,900,"convert pgm:- -quality %d jpg:%s/%04d.part && mv %s/%04d.part %s/%04d.jpg",jq,out.c_str(),fr,out.c_str(),fr,out.c_str(),fr);FILE*f=popen(nm,"w");fprintf(f,"P5\n%d %d\n255\n",W,2*H+H/2);fwrite(im.data(),1,im.size(),f);pclose(f);}
      else{snprintf(nm,900,"%s/%04d.pgm",out.c_str(),fr);FILE*f=fopen((string(nm)+".part").c_str(),"wb");fprintf(f,"P5\n%d %d\n255\n",W,2*H+H/2);fwrite(im.data(),1,im.size(),f);fclose(f);rename((string(nm)+".part").c_str(),nm);}tr+=now()-a0;}
    if(tagOut.size()&&fr==(int)num("tagat",80)){fprintf(stderr,"tag moment without a picture\n");return 1;}
    if(fr==last)break;
    // ---- on to the next picture ----
    float vm=0;
    #pragma omp parallel for simd reduction(max:vm)
    for(size_t o=0;o<N;o++)vm=max(vm,max(fabsf(q.u[o]),max(fabsf(q.v[o]),fabsf(q.w[o]))));
    if(rate(t)>0)vm=max(vm,U*1.6f*rate(t));for(auto&p:pf)vm=max(vm,1.5f*rate2(p,t));
    int sub=min(6,max(1,(int)ceilf(vm/fps/hh/3.2f)));float dt=1.f/fps/sub;
    for(int s=0;s<sub;s++,t+=dt){
      // new ink: born evenly in balls that swell, and leaves them through their skin, faster here and slower there
      double c0=now();fill(src.begin(),src.end(),0.f);
      auto emit=[&](float X,float Y,float Z,float R,float speed,auto shape){
        auto target=[&](float x,float y,float z,float&d){float r=sqrtf(x*x+y*y+z*z)+1e-5f;d=shape(x/r,y/r,z/r);return min(r/R,1.f)*d*speed;};
        double flux=0,cells=0,shell=0;int r=ceilf(R*1.35f/hh)+1,ci=X/hh,cj=Y/hh,cK=Z/hh;
        for(int k=cK-r;k<=cK+r;k++)for(int j=cj-r;j<=cj+r;j++)for(int i=ci-r;i<=ci+r;i++){if(i<1||j<1||k<1||i>=NX-1||j>=NY-1||k>=NZ-1)continue;float x=(i+.5f)*hh-X,y=(j+.5f)*hh-Y,z=(k+.5f)*hh-Z,l=sqrtf(x*x+y*y+z*z);size_t o=ID(i,j,k);
          float d;float w=1-sm(R*.95f,R*1.3f,l);if(w>0){float a=target(x-.5f*hh,y,z,d);q.u[o]+=w*(a*(x-.5f*hh)/(l+1e-4f)-q.u[o]);a=target(x,y-.5f*hh,z,d);q.v[o]+=w*(a*(y-.5f*hh)/(l+1e-4f)-q.v[o]);a=target(x,y,z-.5f*hh,d);q.w[o]+=w*(a*(z-.5f*hh)/(l+1e-4f)-q.w[o]);}
          if(l<R)cells++;if(l>R*.85f&&l<R){target(x,y,z,d);flux+=d;shell++;}}
        double mean=shell?flux/shell:.42,Q=4*M_PI*R*R*speed*mean,div=Q/(cells*hh*hh*hh);
        for(int k=cK-r;k<=cK+r;k++)for(int j=cj-r;j<=cj+r;j++)for(int i=ci-r;i<=ci+r;i++){if(i<1||j<1||k<1||i>=NX-1||j>=NY-1||k>=NZ-1)continue;float x=(i+.5f)*hh-X,y=(j+.5f)*hh-Y,z=(k+.5f)*hh-Z;if(sqrtf(x*x+y*y+z*z)<R)src[ID(i,j,k)]+=div;}
        size_t want=min(cap,(size_t)(born+Q*dt*n0));for(size_t a=born;a<want;a++)grain(a,np++,X,Y,Z,R);born=want;};
      if(rate(t)>0)emit(ox,oy,oz,R,U*rate(t),[&](float nx,float ny,float nz){float f=.16f;for(auto&j:js)f+=j.s*expf(-j.k*(1-(nx*j.x+ny*j.y+nz*j.z)));return f*(1+.55f*vn(nx*4.2f+t*5,ny*4.2f,nz*4.2f-t*3,seed+9)+.35f*vn(nx*9,ny*9+t*9,nz*9,seed+10));});
      for(size_t e=0;e<pf.size();e++){const Puff&p=pf[e];float u=rate2(p,t);if(u>0)emit(ox+p.x,oy+p.y,oz+p.z,p.r,u,[&](float nx,float ny,float nz){float f=.12f;for(auto&j:p.l)f+=j.s*expf(-j.k*(1-(nx*j.x+ny*j.y+nz*j.z)));return max(0.f,f*(1+.8f*vn(nx*3.6f+e*5,ny*3.6f+t*6,nz*3.6f,seed+51)+.6f*vn(nx*8-t*9,ny*8,nz*8+e,seed+52)));});}
      ck[5]=max(ck[5],(double)born/n0);
      // clear water from behind pushes the ink out of the middle at the end
      if(t>clear0&&Qc>0){float k=sm(clear0,clear0+.35f,t);
        #pragma omp parallel for schedule(dynamic,2)
        for(int kk=0;kk<NZ;kk++)for(int j=0;j<NY;j++)for(int i=0;i<NX;i++){float x=(i+.5f)*hh-ox,y=(j+.5f)*hh-oy;float e=x*x/(2.6f*2.6f)+y*y/(1.1f*1.1f);if(e<4)src[ID(i,j,kk)]+=Qc*3.2f*k*expf(-e*1.2f);}
        #pragma omp parallel for schedule(static)
        for(size_t o=0;o<N;o++)q.v[o]-=num_sink*k*dt;}
      ck[0]+=now()-c0;c0=now();
      // weight of the ink, small whirls kept alive, the stroke of the word
      if(s==0)deposit(n0);float kick=0;{float a=(t-strike);if(a>=0&&a<.09f)kick=num("kick",55)*(1-a/.09f);}
      static F cx,cy,cz,cm;cx.resize(N);cy.resize(N);cz.resize(N);cm.resize(N);size_t sz=(size_t)NX*NY;
      #pragma omp parallel for schedule(dynamic,2)
      for(int k=1;k<NZ-1;k++)for(int j=1;j<NY-1;j++)for(int i=1;i<NX-1;i++){size_t o=ID(i,j,k);
        auto U_=[&](size_t e){return .5f*(q.u[e]+q.u[e+1]);};auto V_=[&](size_t e){return .5f*(q.v[e]+q.v[e+NX]);};auto W_=[&](size_t e){return .5f*(q.w[e]+q.w[min(N-1,e+sz)]);};
        float a=.5f*(W_(o+NX)-W_(o-NX)-V_(o+sz)+V_(o-sz)),b=.5f*(U_(o+sz)-U_(o-sz)-W_(o+1)+W_(o-1)),d=.5f*(V_(o+1)-V_(o-1)-U_(o+NX)+U_(o-NX));cx[o]=a;cy[o]=b;cz[o]=d;cm[o]=sqrtf(a*a+b*b+d*d);}
      float wind=num("wind",1.6);
      #pragma omp parallel for schedule(dynamic,2)
      for(int k=2;k<NZ-2;k++)for(int j=2;j<NY-2;j++)for(int i=2;i<NX-2;i++){size_t o=ID(i,j,k);float gx=cm[o+1]-cm[o-1],gy=cm[o+NX]-cm[o-NX],gz=cm[o+sz]-cm[o-sz],g=1/(sqrtf(gx*gx+gy*gy+gz*gz)+1e-3f);gx*=g;gy*=g;gz*=g;
        float e=conf/hh*dt*.5f*min(1.f,cm[o]*.6f);q.u[o]+=e*(gy*cz[o]-gz*cy[o]);q.v[o]+=e*(gz*cx[o]-gx*cz[o])-B*dt*.5f*(rho[o]+rho[o-NX]);q.w[o]+=e*(gx*cy[o]-gy*cx[o]);
        if(kick>0){float x=(i+.5f)*hh-ox,y=(j+.5f)*hh-oy,z=(k+.5f)*hh-oz;float xx=x-min(max(x,.4f),6.2f);float d2=xx*xx+y*y*1.6f+z*z*.5f;float w=kick*dt*expf(-d2/3.2f);float l=1/sqrtf(d2+.12f);float n=1+.8f*vn(x*1.3f,y*1.3f,z*1.3f,seed+30);q.u[o]+=w*xx*l*n;q.v[o]+=w*y*l*n*1.4f;q.w[o]+=w*z*l*n*.6f;}}
      ck[1]+=now()-c0;c0=now();
      // slow large whirls that never rest
      if(wind>0){float ww=wind*dt*sm(.25f,1.f,t);
        const float a=.62f,b=.45f*t;auto tab=[&](int n,float f,float p){F r(n);for(int e=0;e<n;e++)r[e]=sinf(f*e*hh+p);return r;};const float P=1.5707963f;
        F uy=tab(NY,a*1.3f,b+1.1f),uz=tab(NZ,a,P-b),uy2=tab(NY,2.1f*a,-1.7f*b),uz2=tab(NZ,1.9f*a,P+.4f),vz=tab(NZ,a*1.2f,b+2.3f),vx=tab(NX,a,P+b),vz2=tab(NZ,2.3f*a,b),vx2=tab(NX,1.8f*a,P-1.3f*b),wx=tab(NX,a*1.1f,.7f-b),wy=tab(NY,a*1.4f,P+b),wx2=tab(NX,2*a,b),wy2=tab(NY,2.2f*a,P-b);
        #pragma omp parallel for schedule(dynamic,2)
        for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++){size_t o=ID(0,j,k);float cu=ww*(uy[j]*uz[k]+.6f*uy2[j]*uz2[k]),cv=ww*vz[k],cv2=ww*.6f*vz2[k],cw=ww*wy[j],cw2=ww*.6f*wy2[j];
          #pragma omp simd
          for(int i=0;i<NX;i++){q.u[o+i]+=cu;q.v[o+i]+=cv*vx[i]+cv2*vx2[i];q.w[o+i]+=cw*wx[i]+cw2*wx2[i];}}}
      ck[2]+=now()-c0;c0=now();
      // the water comes to rest, and what reaches the walls does not come back
      {float drag=num("drag",.7)*sm(.35f,1.1f,t)*(1-.6f*sm(clear0-.1f,clear0+.1f,t)),top=t<.6f?90.f:t<strike-.05f?14.f:22.f;
        #pragma omp parallel for schedule(dynamic,2)
        for(int k=0;k<NZ;k++)for(int j=0;j<NY;j++){size_t o=ID(0,j,k);float b=min(min(j,NY-1-j),min(k,NZ-1-k));
          #pragma omp simd
          for(int i=0;i<NX;i++){float e=min(b,(float)min(i,NX-1-i));float w=e<9?(1-e/9):0;float f=1/(1+dt*(drag+22*w*w));auto cl=[&](float a){a*=f;return a>top?top:a<-top?-top:a;};q.u[o+i]=cl(q.u[o+i]);q.v[o+i]=cl(q.v[o+i]);q.w[o+i]=cl(q.w[o+i]);}}}
      // advection and reflection
      float hd=.5f*dt/hh;int cy1=num("cycles",2);
      paths(q,hd);carry(q.u,q2.u,t1,0);carry(q.v,q2.v,t1,1);carry(q.w,q2.w,t1,2);q3.u=q2.u;q3.v=q2.v;q3.w=q2.w;project(q2,cy1);
      #pragma omp parallel for simd schedule(static,65536)
      for(size_t o=0;o<N;o++){q3.u[o]=2*q2.u[o]-q3.u[o];q3.v[o]=2*q2.v[o]-q3.v[o];q3.w[o]=2*q2.w[o]-q3.w[o];}
      ck[3]+=now()-c0;c0=now();moveGrains(q2,dt);ck[4]+=now()-c0;c0=now();
      paths(q2,hd);carry(q3.u,q.u,t1,0);carry(q3.v,q.v,t1,1);carry(q3.w,q.w,t1,2);project(q,cy1);ck[3]+=now()-c0;
    }
    if(fr%(int)num("say",10)==0)fprintf(stderr,"%d: %.0f s (%.0f s pictures), %d steps, fastest %.1f, %.1f M grains\n",fr,now()-T0,tr,sub,vm,np/1e6);
  }
  fprintf(stderr,"source %.1f weight %.1f wind %.1f flow %.1f grains %.1f pictures %.1f, ink %.1f of %.1f\n",ck[0],ck[1],ck[2],ck[3],ck[4],tr,ck[5],vol);
}
