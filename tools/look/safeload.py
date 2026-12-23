import pickle,struct,numpy as np,torch,collections
"""Reads tensors from old PyTorch files without being able to run anything in them."""
KINDS={'FloatStorage':('<f4',torch.float32),'LongStorage':('<i8',torch.int64)}
class Kind:
    def __init__(s,n): s.n=n
def rebuild(st,off,size,stride,*a): return ('T',st,off,tuple(size),tuple(stride))
class U(pickle.Unpickler):
    def find_class(s,m,n):
        if (m,n)==('collections','OrderedDict'): return collections.OrderedDict
        if (m,n)==('torch._utils','_rebuild_tensor_v2'): return rebuild
        if m=='torch' and n in KINDS: return Kind(n)
        raise pickle.UnpicklingError(f'not allowed: {m}.{n}')
    def persistent_load(s,p): assert p[0]=='storage'; return ('S',p[1].n,p[2],p[4])
def load(f):
    import zipfile
    if zipfile.is_zipfile(f): return torch.load(f,map_location='cpu',weights_only=True)
    with open(f,'rb') as h:
        assert U(h).load()==0x1950a86a20f9469cfc6c; assert U(h).load()==1001; U(h).load(); obj=U(h).load(); keys=U(h).load(); data={}; kinds={}
        def walk(o):
            if isinstance(o,dict): [walk(v) for v in o.values()]
            elif isinstance(o,tuple) and o and o[0]=='T': kinds[o[1][2]]=o[1][1]
        walk(obj)
        for k in keys: n=struct.unpack('<q',h.read(8))[0]; t=np.dtype(KINDS[kinds[k]][0]); data[k]=np.frombuffer(h.read(n*t.itemsize),t).copy()
    def fix(o):
        if isinstance(o,dict): return collections.OrderedDict((k,fix(v)) for k,v in o.items())
        if isinstance(o,tuple) and o and o[0]=='T': _,s,off,size,st=o; return torch.from_numpy(np.lib.stride_tricks.as_strided(data[s[2]][off:],size,[x*data[s[2]].itemsize for x in st]).copy())
        return o
    return fix(obj)
