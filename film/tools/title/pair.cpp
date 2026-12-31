// Which drop of a written letter becomes which drop of the set one, so that all ways together are shortest (Jonker-Volgenant). stdin: n, then n times x y, then n times x y; stdout: for every first point the number of its second.
#include <cstdio>
#include <vector>
#include <cmath>
using namespace std;
int main(){int n;while(scanf("%d",&n)==1){vector<double> ax(n),ay(n),bx(n),by(n);for(int i=0;i<n;i++)if(scanf("%lf %lf",&ax[i],&ay[i])!=2)return 1;for(int i=0;i<n;i++)if(scanf("%lf %lf",&bx[i],&by[i])!=2)return 1;
  vector<double> u(n+1),v(n+1);vector<int> p(n+1),way(n+1);
  for(int i=1;i<=n;i++){p[0]=i;int j0=0;vector<double> m(n+1,1e18);vector<char> used(n+1,0);do{used[j0]=1;int i0=p[j0],j1=0;double d=1e18;for(int j=1;j<=n;j++)if(!used[j]){double dx=ax[i0-1]-bx[j-1],dy=ay[i0-1]-by[j-1],c=dx*dx+dy*dy-u[i0]-v[j];if(c<m[j]){m[j]=c;way[j]=j0;}if(m[j]<d){d=m[j];j1=j;}}
    for(int j=0;j<=n;j++)if(used[j]){u[p[j]]+=d;v[j]-=d;}else m[j]-=d;j0=j1;}while(p[j0]);do{int j1=way[j0];p[j0]=p[j1];j0=j1;}while(j0);}
  vector<int> r(n);for(int j=1;j<=n;j++)r[p[j]-1]=j-1;for(int i=0;i<n;i++)printf("%d ",r[i]);printf("\n");}}
