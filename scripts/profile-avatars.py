"""Generate the shared Mirror preset artwork with Pillow."""
from PIL import Image, ImageDraw
from pathlib import Path

ink, cream, gold, coral = '#202039', '#fff0d7', '#ffbf43', '#ff644e'
for name,bg in zip('fox owl cat bear planet rocket moon alien popcorn camera ticket glasses'.split(),
                   '663982 176568 cc6454 2c567c 373281 155884 41508c 793461 298479 cc5344 5948a1 236590'.split()):
    im=Image.new('RGB',(256,256),'#'+bg)
    d=ImageDraw.Draw(im)
    def oval(x,y,r,c,h=None):
        h=h or r
        d.ellipse((x-r,y-h,x+r,y+h),c)
    def box(x,y,w,h,c,r=10):
        d.rounded_rectangle((x,y,x+w,y+h),r,c)
    def eyes(y):
        for x in (98,158):
            oval(x,y,8,ink,12)
            oval(x-2,y-4,3,'white')
    for x,y in [(31,45),(215,198),(200,33),(40,175)]:
        d.polygon([(x,y-10),(x+3,y-3),(x+10,y),(x+3,y+3),(x,y+10),(x-3,y+3),(x-10,y),(x-3,y-3)],cream)
    if name in ('fox','owl','cat','bear'):
        fur=dict(fox='#fc8238',owl='#e79954',cat='#b898ee',bear='#bd7044')[name]
        for x in (67,189):
            if name=='bear':
                oval(x,91,34,fur)
                oval(x,91,20,ink)
            else:
                d.polygon([(x-26,117),(x+26,117),(x+(-24 if x<128 else 24),51)],fur)
        oval(128,148,87,fur,77)
        if name=='owl':
            for x in (91,165): oval(x,139,39,cream)
            d.polygon([(112,171),(144,171),(128,191)],gold)
        else:
            for x in (108,148): oval(x,179,34,cream,26)
            oval(128,169,13,ink,9)
        eyes(139)
    elif name=='planet':
        oval(128,128,69,gold)
        d.arc((12,91,244,165),0,360,coral,15)
        d.arc((12,91,244,165),0,180,cream,9)
        eyes(112)
    elif name=='rocket':
        d.polygon([(128,64),(48,197),(128,175),(208,197)],coral)
        oval(128,181,19,gold,49)
        oval(128,121,44,cream,84)
        oval(128,112,27,ink)
        oval(128,112,19,'#60d5db')
        box(90,176,76,19,ink)
    elif name=='moon':
        oval(128,128,85,cream)
        oval(173,90,72,'#'+bg)
        for x,y in [(84,99),(79,154),(132,188)]: oval(x,y,11,'#e2be99')
    elif name=='alien':
        for x in (78,178):
            d.line((128,135,x,55),cream,6)
            oval(x,55,12,gold)
        oval(128,145,89,'#80e8bc',68)
        eyes(140)
        d.arc((106,144,150,178),0,180,ink,5)
    elif name=='popcorn':
        for x,y in [(81,94),(114,68),(149,76),(178,96),(118,101),(150,107)]:
            oval(x,y,29,gold)
            oval(x,y-5,25,cream)
        d.polygon([(52,110),(204,110),(181,219),(75,219)],coral)
        for x in (98,137): box(x,112,20,100,cream,2)
        box(48,106,160,17,cream)
    elif name=='camera':
        box(74,57,75,51,ink)
        box(37,81,182,122,cream,23)
        oval(128,142,51,ink)
        oval(128,142,35,'#4782a4')
        oval(116,128,10,cream)
        oval(195,104,8,coral)
    elif name=='ticket':
        box(32,75,192,110,gold)
        for x in (32,224): oval(x,130,16,'#'+bg)
        for y in range(80,180,18): box(165,y,5,10,ink)
        eyes(128)
    else:
        box(38,84,180,89,cream,16)
        box(47,94,76,69,coral)
        box(133,94,76,69,'#42cadd')
        for x in (62,148): d.line((x,129,x+17,110),cream,6)
    for folder in ('android-app/core-data/src/main/res/drawable-nodpi','desktop/public/avatars','ios/public/avatars'):
        path=Path(folder)
        path.mkdir(parents=True,exist_ok=True)
        im.save(path/f'avatar_{name}.png')
