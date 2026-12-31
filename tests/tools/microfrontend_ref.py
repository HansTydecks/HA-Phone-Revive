import sys, math, random, struct
from pymicro_features import MicroFrontend
random.seed(7)
sr=16000
N=sr*3
s=[]
for i in range(N):
    t=i/sr
    v=0.0
    if t<1: v=8000*math.sin(2*math.pi*440*t)
    elif t<2: v=6000*math.sin(2*math.pi*(200+3000*(t-1))*t)
    else: v=random.gauss(0,3000)
    v+= random.gauss(0,200)
    # quiet / loud bursts
    if 2.5<t<2.7: v*=0.01
    if 0.5<t<0.6: v*=4
    s.append(max(-32768,min(32767,int(v))))
pcm=struct.pack("<%dh"%N,*s)
open(sys.argv[1],"wb").write(pcm)
fe=MicroFrontend()
out=[]
i=0
while i+320<=len(pcm):
    r=fe.process_samples(pcm[i:i+320])
    i+=r.samples_read*2
    if r.features: out.append(" ".join(str(round(f/0.0390625)) for f in r.features))
open(sys.argv[2],"w").write("\n".join(out)+"\n")
print(len(out))
