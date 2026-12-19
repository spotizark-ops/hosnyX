/* ENGINE START */
const E=(()=>{
const bd=new Int8Array(128);let side=0,castle=0,ep=-1,bias=-1;const ksq=[4,116];
const VAL=[0,100,320,330,500,900,20000];
const N_D=[33,31,18,14,-14,-18,-31,-33],B_D=[15,17,-15,-17],R_D=[1,-1,16,-16],K_D=[1,-1,16,-16,15,17,-15,-17];
const CM=new Uint8Array(128).fill(15);CM[0]=13;CM[4]=12;CM[7]=14;CM[112]=7;CM[116]=3;CM[119]=11;
const stack=[],MATE=30000,INF=1e6;
let nodes=0,deadline=0,aborted=false;const K1=new Int32Array(64),K2=new Int32Array(64),HI=new Int32Array(16384);
/* zobrist */
let seed=0x9e3779b9|0;const rnd=()=>{seed^=seed<<13;seed^=seed>>>17;seed^=seed<<5;return seed|0};
const Z1=new Int32Array(16*128),Z2=new Int32Array(16*128),C1=new Int32Array(16),C2=new Int32Array(16),E1=new Int32Array(8),E2=new Int32Array(8);
for(let i=0;i<Z1.length;i++){Z1[i]=rnd();Z2[i]=rnd()}for(let i=0;i<16;i++){C1[i]=rnd();C2[i]=rnd()}for(let i=0;i<8;i++){E1[i]=rnd();E2[i]=rnd()}
const S1=rnd(),S2=rnd();let h1=0,h2=0;
/* transposition table */
const TB=19,TS=1<<TB,TM=TS-1;let tk1=null,tk2,td,tf,ts,tm;
function ensureTT(){if(tk1)return;tk1=new Int32Array(TS);tk2=new Int32Array(TS);td=new Int8Array(TS).fill(-1);tf=new Int8Array(TS);ts=new Int32Array(TS);tm=new Int32Array(TS)}
function hashAll(){h1=0;h2=0;for(let r=0;r<8;r++)for(let f=0;f<8;f++){const sq=r*16+f,p=bd[sq];if(p){h1^=Z1[p*128+sq];h2^=Z2[p*128+sq]}}
 if(side){h1^=S1;h2^=S2}h1^=C1[castle];h2^=C2[castle];if(ep!==-1){h1^=E1[ep&7];h2^=E2[ep&7]}}
function load(fen){bd.fill(0);const [pp,s,c,e]=fen.split(' ');let r=7,f=0;
 for(const ch of pp){if(ch==='/'){r--;f=0}else if(ch>='1'&&ch<='8')f+=+ch;else{const t='pnbrqk'.indexOf(ch.toLowerCase())+1,col=ch===ch.toUpperCase()?0:1,sq=r*16+f;bd[sq]=t|(col<<3);if(t===6)ksq[col]=sq;f++}}
 side=s==='w'?0:1;castle=0;if(c.includes('K'))castle|=1;if(c.includes('Q'))castle|=2;if(c.includes('k'))castle|=4;if(c.includes('q'))castle|=8;
 ep=e&&e!=='-'?(+e[1]-1)*16+(e.charCodeAt(0)-97):-1;stack.length=0;hashAll()}
function attacked(sq,by){const c=by<<3,pd=by===0?[-15,-17]:[15,17];
 for(const d of pd){const s=sq+d;if(!(s&0x88)&&bd[s]===(1|c))return true}
 for(const d of N_D){const s=sq+d;if(!(s&0x88)&&bd[s]===(2|c))return true}
 for(const d of K_D){const s=sq+d;if(!(s&0x88)&&bd[s]===(6|c))return true}
 for(const d of B_D){let s=sq+d;while(!(s&0x88)){const p=bd[s];if(p){if(p===(3|c)||p===(5|c))return true;break}s+=d}}
 for(const d of R_D){let s=sq+d;while(!(s&0x88)){const p=bd[s];if(p){if(p===(4|c)||p===(5|c))return true;break}s+=d}}
 return false}
function minAtt(sq,by){const c=by<<3,pd=by===0?[-15,-17]:[15,17];let b=0;
 for(const d of pd){const s=sq+d;if(!(s&0x88)&&bd[s]===(1|c))return 100}
 for(const d of N_D){const s=sq+d;if(!(s&0x88)&&bd[s]===(2|c))return 320}
 for(const d of B_D){let s=sq+d;while(!(s&0x88)){const p=bd[s];if(p){if(p===(3|c))return 330;if(p===(5|c))b=900;break}s+=d}}
 for(const d of R_D){let s=sq+d;while(!(s&0x88)){const p=bd[s];if(p){if(p===(4|c))return 500;if(p===(5|c))b=900;break}s+=d}}
 if(b)return b;for(const d of K_D){const s=sq+d;if(!(s&0x88)&&bd[s]===(6|c))return 20000}return 0}
function gen(caps){const ms=[],us=side,c=us<<3,dir=us?-16:16,start=us?6:1,pr=us?0:7;
 for(let r=0;r<8;r++)for(let f=0;f<8;f++){const sq=r*16+f,p=bd[sq];if(!p||(p&8)!==c)continue;const t=p&7;
  if(t===1){const to=sq+dir;
   if(!(to&0x88)&&!bd[to]){if((to>>4)===pr){for(let q=5;q>=2;q--)ms.push(sq|(to<<7)|(q<<14))}else if(!caps){ms.push(sq|(to<<7));if(r===start&&!bd[to+dir])ms.push(sq|((to+dir)<<7)|(4<<17))}}
   for(let k=-1;k<=1;k+=2){const t2=sq+dir+k;if(t2&0x88)continue;const q=bd[t2];
    if(q&&(q&8)!==c){if((t2>>4)===pr){for(let z=5;z>=2;z--)ms.push(sq|(t2<<7)|(z<<14))}else ms.push(sq|(t2<<7))}
    else if(!q&&t2===ep)ms.push(sq|(t2<<7)|(1<<17))}
  }else if(t===2||t===6){const D=t===2?N_D:K_D;for(const d of D){const to=sq+d;if(to&0x88)continue;const q=bd[to];if(!q){if(!caps)ms.push(sq|(to<<7))}else if((q&8)!==c)ms.push(sq|(to<<7))}}
  else{const D=t===3?B_D:t===4?R_D:K_D;for(const d of D){let to=sq+d;while(!(to&0x88)){const q=bd[to];if(!q){if(!caps)ms.push(sq|(to<<7))}else{if((q&8)!==c)ms.push(sq|(to<<7));break}to+=d}}}}
 if(!caps){
  if(us===0){if((castle&1)&&bd[4]===6&&bd[7]===4&&!bd[5]&&!bd[6]&&!attacked(4,1)&&!attacked(5,1)&&!attacked(6,1))ms.push(4|(6<<7)|(2<<17));
   if((castle&2)&&bd[4]===6&&bd[0]===4&&!bd[1]&&!bd[2]&&!bd[3]&&!attacked(4,1)&&!attacked(3,1)&&!attacked(2,1))ms.push(4|(2<<7)|(2<<17))}
  else{if((castle&4)&&bd[116]===14&&bd[119]===12&&!bd[117]&&!bd[118]&&!attacked(116,0)&&!attacked(117,0)&&!attacked(118,0))ms.push(116|(118<<7)|(2<<17));
   if((castle&8)&&bd[116]===14&&bd[112]===12&&!bd[113]&&!bd[114]&&!bd[115]&&!attacked(116,0)&&!attacked(115,0)&&!attacked(114,0))ms.push(116|(114<<7)|(2<<17))}}
 return ms}
function make(m){const from=m&127,to=(m>>7)&127,pr=(m>>14)&7,fl=m>>17,p=bd[from],cap=bd[to],us=side;
 stack.push(castle,ep,cap,m,p,h1,h2);
 let a=h1^S1,b=h2^S2;
 a^=Z1[p*128+from];b^=Z2[p*128+from];
 if(cap){a^=Z1[cap*128+to];b^=Z2[cap*128+to]}
 const np=pr?(pr|(us<<3)):p;bd[to]=np;bd[from]=0;a^=Z1[np*128+to];b^=Z2[np*128+to];
 if(fl===1){const cs=to+(us?16:-16),cp=bd[cs];bd[cs]=0;a^=Z1[cp*128+cs];b^=Z2[cp*128+cs]}
 if(fl===2){let rf,rt;if(to>from){rf=to+1;rt=to-1}else{rf=to-2;rt=to+1}const rk=bd[rf];bd[rt]=rk;bd[rf]=0;a^=Z1[rk*128+rf]^Z1[rk*128+rt];b^=Z2[rk*128+rf]^Z2[rk*128+rt]}
 if((p&7)===6)ksq[us]=to;
 a^=C1[castle];b^=C2[castle];castle&=CM[from]&CM[to];a^=C1[castle];b^=C2[castle];
 if(ep!==-1){a^=E1[ep&7];b^=E2[ep&7]}
 ep=fl===4?(from+to)>>1:-1;if(ep!==-1){a^=E1[ep&7];b^=E2[ep&7]}
 h1=a;h2=b;side^=1;
 return !attacked(ksq[us],us^1)}
function unmake(){h2=stack.pop();h1=stack.pop();const p=stack.pop(),m=stack.pop(),cap=stack.pop(),e=stack.pop(),c=stack.pop(),from=m&127,to=(m>>7)&127,fl=m>>17;
 side^=1;const us=side;bd[from]=p;bd[to]=cap;castle=c;ep=e;
 if(fl===1){bd[to+(us?16:-16)]=1|((us^1)<<3)}
 if(fl===2){if(to>from){bd[to+1]=bd[to-1];bd[to-1]=0}else{bd[to-2]=bd[to+1];bd[to+1]=0}}
 if((p&7)===6)ksq[us]=from}
function perft(d){if(!d)return 1;let n=0;for(const m of gen(false)){if(make(m))n+=perft(d-1);unmake()}return n}
/* eval */
const wc=new Int8Array(8),bc=new Int8Array(8),wmin=new Int8Array(8),bmax=new Int8Array(8);
function evaluate(){wc.fill(0);bc.fill(0);wmin.fill(9);bmax.fill(-1);let np=[0,0],bp=[0,0],s=0;
 for(let r=0;r<8;r++)for(let f=0;f<8;f++){const p=bd[r*16+f];if(!p)continue;const t=p&7;
  if(t===1){if(p&8){bc[f]++;if(r>bmax[f])bmax[f]=r}else{wc[f]++;if(r<wmin[f])wmin[f]=r}}
  else if(t!==6)np[p>>3]+=VAL[t]}
 const eg=np[0]+np[1]<2600;
 for(let r=0;r<8;r++)for(let f=0;f<8;f++){const sq=r*16+f,p=bd[sq];if(!p)continue;const t=p&7,bl=p>>3,adv=bl?7-r:r,
   c=(3.5-Math.abs(f-3.5))+(3.5-Math.abs(r-3.5));let x=VAL[t];
  if(t===1){x+=adv*6+((f===3||f===4)?adv*3:0);const own=bl?bc:wc;
   if((f>0?own[f-1]:0)+(f<7?own[f+1]:0)===0)x-=10;if(own[f]>1)x-=8;
   let pass=true;for(let k=Math.max(0,f-1);k<=Math.min(7,f+1);k++){if(bl?(wmin[k]<r):(bmax[k]>r))pass=false}
   if(pass)x+=10+adv*adv*2}
  else if(t===2)x+=(c-4)*9-(adv===0?10:0);
  else if(t===3){x+=(c-4)*5-(adv===0?10:0);bp[bl]++}
  else if(t===4){const own=bl?bc:wc,opp=bl?wc:bc;if(!own[f])x+=(opp[f]?8:20);if(adv===6)x+=12}
  else if(t===6){
   if(eg)x+=(c-4)*12;else{if(adv===0){x+=(f<=2||f>=6)?30:0;for(let k=-1;k<=1;k++){const ff=f+k;if(ff>=0&&ff<8&&bd[(bl?r-1:r+1)*16+ff]===(1|(bl<<3)))x+=8}
     if(f>=3&&f<=4&&!(castle&(bl?12:3)))x-=22}else x-=25}}
  if(bias===bl&&(t===2||t===3||t===5)){const ek=ksq[bl^1],dd=Math.max(Math.abs(f-(ek&7)),Math.abs(r-(ek>>4)));if(dd<6)x+=(6-dd)*(t===5?3:4)}
  s+=bl?-x:x}
 if(bp[0]>=2)s+=25;if(bp[1]>=2)s-=25;
 return (side?-s:s)+8}
/* search */
function hasPieces(us){const c=us<<3;for(let r=0;r<8;r++)for(let f=0;f<8;f++){const p=bd[r*16+f];if(p&&(p&8)===c){const t=p&7;if(t>=2&&t<=5)return true}}return false}
function order(ms,ply,ttm){const k=new Float64Array(ms.length);
 for(let i=0;i<ms.length;i++){const m=ms[i],from=m&127,to=(m>>7)&127,pr=(m>>14)&7,v=bd[to]&7;let s;
  if(m===ttm)s=20000;else if(v||(m>>17)===1)s=10000+(v||1)*100-(bd[from]&7);else if(pr)s=9000+pr;else if(m===K1[ply])s=8000;else if(m===K2[ply])s=7900;else s=Math.min(HI[from*128+to],6000);
  k[i]=s*4194304+m}
 k.sort((a,b)=>b-a);for(let i=0;i<ms.length;i++)ms[i]=k[i]%4194304;return ms}
function qs(alpha,beta){if((++nodes&1023)===0&&Date.now()>deadline)aborted=true;if(aborted)return 0;
 const st=evaluate();if(st>=beta)return st;if(st>alpha)alpha=st;
 const ms=order(gen(true),63,0);
 for(const m of ms){const v=bd[(m>>7)&127]&7;if(!((m>>14)&7)&&st+VAL[v||1]+200<alpha)continue;
  if(!make(m)){unmake();continue}const s=-qs(-beta,-alpha);unmake();if(aborted)return 0;if(s>=beta)return s;if(s>alpha)alpha=s}
 return alpha}
function search(d,alpha,beta,ply,nul){if((++nodes&1023)===0&&Date.now()>deadline)aborted=true;if(aborted)return 0;
 if(ply>=60)return evaluate();
 const us=side,chk=attacked(ksq[us],us^1);if(chk)d++;if(d<=0)return qs(alpha,beta);
 const idx=(h1>>>0)&TM;let ttm=0;
 if(tk1[idx]===h1&&tk2[idx]===h2){ttm=tm[idx];if(td[idx]>=d){let sc=ts[idx];if(sc>MATE-200)sc-=ply;else if(sc<-MATE+200)sc+=ply;const fg=tf[idx];
   if(fg===0)return sc;if(fg===1&&sc>=beta)return sc;if(fg===2&&sc<=alpha)return sc}}
 if(!chk&&d<=3&&beta<MATE-200&&beta>-MATE+200){const se=evaluate();if(se-130*d>=beta)return se}
 if(nul&&!chk&&d>=3&&hasPieces(us)&&beta<MATE-200){const e=ep,sa=h1,sb=h2;side^=1;ep=-1;h1^=S1;h2^=S2;if(e!==-1){h1^=E1[e&7];h2^=E2[e&7]}
  const s=-search(d-3,-beta,-beta+1,ply+1,false);side^=1;ep=e;h1=sa;h2=sb;if(aborted)return 0;if(s>=beta)return s}
 const a0=alpha,ms=order(gen(false),ply,ttm);let legal=0,best=-INF,bm=0;
 for(let i=0;i<ms.length;i++){const m=ms[i],to=(m>>7)&127,quiet=!bd[to]&&!((m>>14)&7)&&(m>>17)!==1;
  if(!make(m)){unmake();continue}legal++;let s;
  if(legal>4&&d>=3&&quiet&&!chk&&!attacked(ksq[side],side^1)){s=-search(d-2,-alpha-1,-alpha,ply+1,true);if(s>alpha&&!aborted)s=-search(d-1,-beta,-alpha,ply+1,true)}
  else s=-search(d-1,-beta,-alpha,ply+1,true);
  unmake();if(aborted)return 0;
  if(s>best){best=s;bm=m;if(s>alpha){alpha=s;if(alpha>=beta){if(quiet){K2[ply]=K1[ply];K1[ply]=m;HI[(m&127)*128+to]+=d*d}break}}}}
 if(!legal)return chk?-MATE+ply:0;
 let sv=best;if(sv>MATE-200)sv+=ply;else if(sv<-MATE+200)sv-=ply;
 if(td[idx]<=d||tk1[idx]!==h1){tk1[idx]=h1;tk2[idx]=h2;td[idx]=d>127?127:d;ts[idx]=sv;tm[idx]=bm;tf[idx]=best<=a0?2:best>=beta?1:0}
 return best}
function rootSearch(depth,N,ord){const top=[];
 for(const m of ord){if(!make(m)){unmake();continue}
  const alpha=top.length>=N?top[N-1].s:-INF;const s=-search(depth-1,-INF,-alpha,1,true);unmake();if(aborted)return null;
  if(top.length<N||s>alpha){top.push({m,s});top.sort((a,b)=>b.s-a.s);if(top.length>N)top.pop()}}
 return top}
const sqn=s=>'abcdefgh'[s&7]+((s>>4)+1),sqi=n=>(+n[1]-1)*16+(n.charCodeAt(0)-97);
const dec=(m,s)=>({from:sqn(m&127),to:sqn((m>>7)&127),promo:'  nbrq'[(m>>14)&7].trim()||undefined,s});
async function think(fen,ms,N,maxD,cb,alive,opts){ensureTT();const t0=Date.now(),sl=opts&&opts.slice||0;bias=opts&&opts.bias!=null?opts.bias:-1;load(fen);
 let ord=gen(false).filter(m=>{const ok=make(m);unmake();return ok});if(!ord.length)return[];
 let res=[];K1.fill(0);K2.fill(0);HI.fill(0);
 for(let d=1;d<=maxD;d++){load(fen);deadline=sl?Math.min(t0+ms,Date.now()+sl):t0+ms;if(d===1)deadline=Date.now()+2000;aborted=false;nodes=0;
  const r=rootSearch(d,N,ord);if(!r)break;if(!r.length)break;
  res=r.map(x=>dec(x.m,x.s));res.depth=d;ord=[...r.map(x=>x.m),...ord.filter(m=>!r.some(x=>x.m===m))];
  if(cb)cb(res,d);if(ord.length===1||Math.abs(r[0].s)>MATE-100||Date.now()-t0>ms*0.8)break;
  await new Promise(z=>setTimeout(z));if(alive&&!alive())return null}
 return res}
function sac(fen,from,to,promo){load(fen);const f=sqi(from),t=sqi(to);
 for(const m of gen(false)){if((m&127)===f&&((m>>7)&127)===t&&(!((m>>14)&7)||'  nbrq'[(m>>14)&7]===promo)){const cap=VAL[(bd[t]&7)||((m>>17)===1?1:0)],us=side;
  if(!make(m))return 0;const p=bd[t]&7;if(p<2||p>5)return 0;const v=VAL[p],a=minAtt(t,us^1),dfd=minAtt(t,us)>0;
  if(!a)return cap;return cap-(!dfd?v:(a<v?v-a:0))}}return 0}
function scoreMoves(fen,lst,depth,ms){ensureTT();bias=-1;load(fen);deadline=Date.now()+ms;aborted=false;const out=[];
 for(const x of lst){const f=sqi(x.from),t=sqi(x.to);
  for(const m of gen(false)){if((m&127)===f&&((m>>7)&127)===t&&(!((m>>14)&7)||'  nbrq'[(m>>14)&7]===x.promo)){
   if(!make(m)){unmake();break}const s=-search(depth-1,-INF,INF,1,true);unmake();if(!aborted)out.push({from:x.from,to:x.to,promo:x.promo,s});break}}}
 return out}
function legalUci(fen){load(fen);return gen(false).filter(m=>{const ok=make(m);unmake();return ok}).map(m=>sqn(m&127)+sqn((m>>7)&127)+('  nbrq'[(m>>14)&7].trim()||''))}
return{load,perft,think,sac,scoreMoves,evaluate,legalUci};
})();
/* ENGINE END */