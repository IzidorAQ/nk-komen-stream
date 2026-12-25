# Ikona aplikacije iz klubskega grba. Zagon: python3 branding/make_icon.py branding/grb-vir.png app/src/main/res branding
import sys, math
from PIL import Image, ImageDraw, ImageFilter
src, res, preview = sys.argv[1], sys.argv[2], sys.argv[3]
GREEN = (61, 158, 59)
im = Image.open(src).convert("RGB")
W, H = im.size
# izreži grb: zapolni zeleno ozadje od robov
mask = Image.new("L", (W, H), 0)
work = im.copy()
for p in [(0,0),(W-1,0),(0,H-1),(W-1,H-1),(W//2,0),(W//2,H-1),(0,H//2),(W-1,H//2)]:
    ImageDraw.floodfill(work, p, (255,0,255), thresh=70)
px = work.load(); mp = mask.load()
for y in range(H):
    for x in range(W):
        mp[x,y] = 0 if px[x,y] == (255,0,255) else 255
mask = mask.filter(ImageFilter.MedianFilter(5))
bbox = mask.getbbox()
crest = im.crop(bbox); cm = mask.crop(bbox)
crest.putalpha(cm)
bg_color = tuple(int(v) for v in im.getpixel((5,5)))
print("bbox", bbox, "bg", bg_color)

S = 1728  # 108 dp × 16 (za ostro pomanjšanje)
dp = S / 108
def fit_scale(radius):
    a = cm.load(); w, h = cm.size
    pts = [(x, y) for y in range(0, h, 2) for x in range(0, w, 2) if a[x, y] > 128]
    # središče = sredina okvirja, grb malce višje
    best = 0
    for sc in [i/1000 for i in range(200, 3000, 5)]:
        ok = all(math.hypot((x - w/2)*sc, (y - h/2)*sc) <= radius for x, y in pts[::7])
        if ok: best = sc
        else: break
    return best
sc = fit_scale(33 * dp)  # znotraj ~69 dp kroga (varno območje maske)
cw, ch = int(crest.width*sc), int(crest.height*sc)
cr = crest.resize((cw, ch), Image.LANCZOS)
fg = Image.new("RGBA", (S, S), (0,0,0,0))
fg.alpha_composite(cr, ((S-cw)//2, (S-ch)//2))
# značka »v živo«: rdeč krog z belim obročem in piko (snemanje/prenos)
d = ImageDraw.Draw(fg)
cx, cy, r = S/2 + 15.5*dp, S/2 + 15.5*dp, 8.5*dp
d.ellipse([cx-r-1.6*dp, cy-r-1.6*dp, cx+r+1.6*dp, cy+r+1.6*dp], fill=(255,255,255,255))
d.ellipse([cx-r, cy-r, cx+r, cy+r], fill=(220,30,30,255))
d.ellipse([cx-5*dp, cy-5*dp, cx+5*dp, cy+5*dp], outline=(255,255,255,255), width=int(1.3*dp))
d.ellipse([cx-2.6*dp, cy-2.6*dp, cx+2.6*dp, cy+2.6*dp], fill=(255,255,255,255))
rgb = fg.convert("RGB"); a = fg.getchannel("A")
leaf = Image.new("L", (S,S), 0); lp = leaf.load(); rp = rgb.load(); ap = a.load()
for y in range(0, S):
    for x in range(0, S):
        if ap[x,y] > 128:
            r_, g_, b_ = rp[x,y]
            if g_ > 100 and g_ > r_ + 40 and g_ > b_ + 40: lp[x,y] = 255
bd = ImageDraw.Draw(leaf)
bd.ellipse([cx-r, cy-r, cx+r, cy+r], fill=255)
bd.ellipse([cx-5*dp, cy-5*dp, cx+5*dp, cy+5*dp], outline=0, width=int(1.3*dp))
leaf = leaf.filter(ImageFilter.MedianFilter(5))
mono = Image.merge("RGBA", (*[Image.new("L",(S,S),255)]*3, leaf))

import os
for name, f in [("mdpi",1),("hdpi",1.5),("xhdpi",2),("xxhdpi",3),("xxxhdpi",4)]:
    d_ = f"{res}/mipmap-{name}"; os.makedirs(d_, exist_ok=True)
    n = int(108*f)
    fg.resize((n,n), Image.LANCZOS).save(f"{d_}/ic_launcher_foreground.png", optimize=True)
    mono.resize((n,n), Image.LANCZOS).save(f"{d_}/ic_launcher_monochrome.png", optimize=True)
print("#%02X%02X%02X" % bg_color)
# predogled: krog, zaobljen kvadrat, 512 za trgovino
full = Image.new("RGBA", (S,S), bg_color+(255,)); full.alpha_composite(fg)
vis = full.crop((int(18*dp),)*2+(int(90*dp),)*2).resize((512,512), Image.LANCZOS)
vis.convert("RGB").save(f"{preview}/icon-512.png")
pv = Image.new("RGB", (3*300+40, 340), (240,240,240))
circ = Image.new("L",(256,256),0); ImageDraw.Draw(circ).ellipse([0,0,255,255], fill=255)
sq = Image.new("L",(256,256),0); ImageDraw.Draw(sq).rounded_rectangle([0,0,255,255], 60, fill=255)
v256 = vis.resize((256,256), Image.LANCZOS)
for i, m in enumerate([circ, sq, None]):
    if m is None:
        mono_v = Image.new("RGB",(256,256),(40,50,40)); 
        mv = mono.crop((int(18*dp),)*2+(int(90*dp),)*2).resize((256,256), Image.LANCZOS)
        tint = Image.new("RGB",(256,256),(200,230,200)); mono_v.paste(tint,(0,0),mv.getchannel("A"))
        pv.paste(mono_v,(20+i*300,20),circ)
    else: pv.paste(v256,(20+i*300,20),m)
small = vis.resize((48,48), Image.LANCZOS); pv.paste(small, (20, 290))
pv.save(f"{preview}/preview.png")
