// Quiets the picture of the grains without touching the ink: a pixel is averaged with those around it only as far as they differ by no more than chance would make them.
// a = depth of ink, grain = what one grain adds to one pixel (so chance is about sqrt(a * grain)); others follow the same weights. Three rounds, each reaching twice as far.
#pragma once
#include <vector>
#include <cmath>
#include <algorithm>
static void still(std::vector<float>&a,std::vector<float*> others,int W,int H,float grain,float strength,int rounds){
  const float K[3]={.375f,.25f,.0625f};int n=others.size();std::vector<float> A(a.size());std::vector<std::vector<float>> O(n,std::vector<float>(a.size()));float g=grain;
  for(int r=0;r<rounds;r++){int st=1<<r;
    #pragma omp parallel for schedule(dynamic,8)
    for(int y=0;y<H;y++)for(int x=0;x<W;x++){size_t e=(size_t)y*W+x;float c=a[e];
      // the middle itself is noisy: judge by the small mean round it
      float m=0;for(int j=-1;j<=1;j++)for(int i=-1;i<=1;i++){int X=std::min(W-1,std::max(0,x+i*st)),Y=std::min(H-1,std::max(0,y+j*st));m+=a[(size_t)Y*W+X];}m=(m+c)*.1f;
      if(m<=0){A[e]=0;for(int k=0;k<n;k++)O[k][e]=others[k][e];continue;}
      float iv=1/(strength*(m+.5f*g)*g+2e-4f),w=0,s=0,so[4]={0,0,0,0};
      for(int j=-2;j<=2;j++)for(int i=-2;i<=2;i++){int X=std::min(W-1,std::max(0,x+i*st)),Y=std::min(H-1,std::max(0,y+j*st));size_t q=(size_t)Y*W+X;float d=a[q]-m,k=K[abs(i)]*K[abs(j)]*expf(-d*d*iv);w+=k;s+=k*a[q];for(int z=0;z<n;z++)so[z]+=k*others[z][q];}
      if(w<1e-6f){A[e]=c;for(int k=0;k<n;k++)O[k][e]=others[k][e];continue;}
      A[e]=s/w;for(int k=0;k<n;k++)O[k][e]=so[k]/w;}
    a.swap(A);for(int k=0;k<n;k++)std::copy(O[k].begin(),O[k].end(),others[k]);g*=.30f;}
}
