from pathlib import Path
import os
from PIL import Image, ImageDraw, ImageFont

OUT = Path(os.environ.get('OPENWORKBENCH_UI_OUTPUT', Path(__file__).resolve().parent / 'ui-proposals')).expanduser().resolve()
assert str(OUT.resolve()) == str(OUT)
if OUT.exists():
    expected={'A-石墨极简.png','B-暖白茶绿.png','C-深海靛蓝.png','UI方案对比.png'}
    assert {p.name for p in OUT.iterdir()} == expected, 'Refuse to overwrite unrelated user files'
else:
    OUT.mkdir(parents=True)
FONT = '/system/fonts/NotoSansCJK-Regular.ttc'
MONO = '/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf'
fonts = {}
def font(size, mono=False):
    key = (size, mono)
    if key not in fonts:
        fonts[key] = ImageFont.truetype(MONO if mono else FONT, size=size, index=0 if mono else 2)
    return fonts[key]
def text(d, x, y, value, size, color, mono=False):
    d.text((x, y), value, font=font(size, mono), fill=color)
def rr(d, box, radius, fill, outline=None, width=1):
    d.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)
def icon(d, kind, x, y, color, scale=1):
    s=scale; w=max(2,int(2*s))
    if kind=='folder':
        d.line([(x-13*s,y-8*s),(x-13*s,y+10*s),(x+13*s,y+10*s),(x+13*s,y-6*s),(x-1*s,y-6*s),(x-5*s,y-11*s),(x-13*s,y-11*s),(x-13*s,y-8*s)],fill=color,width=w)
    elif kind=='spark':
        d.polygon([(x,y-14*s),(x+4*s,y-4*s),(x+14*s,y),(x+4*s,y+4*s),(x,y+14*s),(x-4*s,y+4*s),(x-14*s,y),(x-4*s,y-4*s)],fill=color)
    elif kind=='history':
        d.arc((x-13*s,y-13*s,x+13*s,y+13*s),35,320,fill=color,width=w)
        d.line([(x,y-8*s),(x,y),(x+7*s,y+4*s)],fill=color,width=w)
        d.polygon([(x-15*s,y-9*s),(x-6*s,y-10*s),(x-13*s,y-1*s)],fill=color)
    elif kind=='plus':
        d.line((x-11*s,y,x+11*s,y),fill=color,width=w); d.line((x,y-11*s,x,y+11*s),fill=color,width=w)
    elif kind=='task':
        d.ellipse((x-12*s,y-12*s,x+12*s,y+12*s),outline=color,width=w)
        d.line([(x-6*s,y),(x-1*s,y+5*s),(x+8*s,y-6*s)],fill=color,width=w)
    elif kind=='send':
        d.polygon([(x-11*s,y-12*s),(x+14*s,y),(x-11*s,y+12*s),(x-7*s,y+2*s),(x+6*s,y),(x-7*s,y-2*s)],fill=color)
    elif kind=='compass':
        d.ellipse((x-13*s,y-13*s,x+13*s,y+13*s),outline=color,width=w)
        d.polygon([(x+6*s,y-7*s),(x+2*s,y+3*s),(x-7*s,y+7*s),(x-2*s,y-3*s)],fill=color)
    elif kind=='bulb':
        d.ellipse((x-8*s,y-11*s,x+8*s,y+5*s),outline=color,width=w)
        d.line((x-5*s,y+8*s,x+5*s,y+8*s),fill=color,width=w)
        d.line((x-4*s,y+11*s,x+4*s,y+11*s),fill=color,width=w)

THEMES = [
    dict(key='A',name='石墨极简',tag='推荐 · 干净、耐看',bg='#F6F7F9',surface='#FFFFFF',ink='#202A34',muted='#616C79',accent='#355C7D',soft='#E7EDF3',line='#DDE2E8',code='#EEF1F4',err='#F8ECEA'),
    dict(key='B',name='暖白茶绿',tag='柔和 · 适合长时间阅读',bg='#F7F5EF',surface='#FFFDF8',ink='#2C342D',muted='#626E5F',accent='#4D6752',soft='#E8EFE2',line='#E0E4D9',code='#F0F2E9',err='#FAEDE7'),
    dict(key='C',name='深海靛蓝',tag='深色优先 · 开发工具感',bg='#111827',surface='#1C2637',ink='#E7EDF6',muted='#9EADC1',accent='#A5B4FC',soft='#293754',line='#344154',code='#182335',err='#352B34'),
]

def phone(t):
    image=Image.new('RGB',(540,1190),t['bg']); d=ImageDraw.Draw(image)
    ink,muted,accent,line=t['ink'],t['muted'],t['accent'],t['line']
    text(d,30,16,'09:41',17,ink)
    d.line((464,25,478,25),fill=ink,width=3)
    rr(d,(485,18,510,30),3,None,ink,2); rr(d,(488,21,505,27),1,ink)
    icon(d,'history',42,83,muted)
    text(d,75,60,'项目讨论',26,ink)
    if t['key']=='B':
        rr(d,(220,69,285,99),12,t['soft']); text(d,235,70,'助手',17,accent)
    elif t['key']=='C':
        text(d,232,69,'/ 助手',17,muted)
    icon(d,'plus',418,84,accent)
    for xx in [488,496,504]: d.ellipse((xx,81,xx+3,84),fill=muted)
    d.line((24,122,516,122),fill=line,width=1)
    rr(d,(226,153,512,222),20 if t['key']!='A' else 15,t['soft'])
    text(d,246,172,'帮我梳理这个项目',21,ink)
    y=260
    icon(d,'spark',36,y+13,accent,.75); text(d,57,y,'工作台助手',16,muted)
    if t['key']=='B':
        rr(d,(24,302,516,605),22,t['surface'],line)
        text(d,43,324,'先从用途、结构和入口看起。',21,ink)
        text(d,43,365,'我会按这三个步骤整理：',19,muted)
        for i,label in enumerate(['阅读 README','确认主要代码入口','梳理运行与开发步骤']):
            yy=414+i*48
            rr(d,(42,yy,72,yy+30),10,t['soft']); text(d,51,yy-1,str(i+1),17,accent)
            text(d,86,yy,label,20,ink)
    else:
        text(d,26,305,'先从用途、结构和入口看起。',21,ink)
        text(d,26,345,'我会按这三个步骤整理：',19,muted)
        for i,label in enumerate(['阅读 README','确认主要代码入口','梳理运行与开发步骤']):
            yy=392+i*44
            text(d,28,yy,f'{i+1}.',19,accent); text(d,61,yy,label,20,ink)
        rr(d,(24,548,516,597),12,t['code'])
        text(d,39,560,'README  >  src  >  tests',18,accent,mono=True)
    # Compact non-critical result summary, not a fake live execution report.
    rr(d,(24,632,516,683),12,t['code'],line)
    icon(d,'task',44,657,muted,.7)
    text(d,64,644,'工具结果 · 示例',17,muted); text(d,436,644,'展开',17,accent)
    # One composer surface: no second text-field frame and no oversized model card.
    rr(d,(23,752,517,1047),22 if t['key']!='B' else 28,t['surface'],line)
    rr(d,(40,770,247,810),13,t['soft'])
    icon(d,'spark',57,790,accent,.55); text(d,74,775,'模型 · 渠道',17,ink)
    d.line([(225,785),(230,790),(235,785)],fill=muted,width=2)
    text(d,391,777,'思考 · 默认',16,muted)
    text(d,43,840,'描述想法，或问一个问题…',20,muted)
    if t['key']=='C':
        d.line((43,836,43,916),fill=accent,width=2)
    d.line((42,957,498,957),fill=line,width=1)
    icon(d,'bulb',58,992,muted,.85); text(d,80,978,'灵感',17,muted)
    icon(d,'folder',182,992,muted,.85); icon(d,'task',256,992,muted,.85)
    button_fill=accent
    rr(d,(445,971,493,1019),18 if t['key']=='A' else 24,button_fill)
    icon(d,'send',468,995,t['bg'] if t['key']=='C' else '#FFFFFF',.72)
    text(d,110,1065,'消息将发送至所选模型服务',15,muted)
    d.line((0,1102,540,1102),fill=line,width=1)
    centers=[90,270,450]
    for x,kind,label in zip(centers,['compass','folder','spark'],['发现','仓库','助手']):
        selected=label=='助手'
        if selected: rr(d,(x-37,1114,x+37,1151),15,t['soft'])
        icon(d,kind,x,1131,accent if selected else muted,.75)
        text(d,x-17,1154,label,16,accent if selected else muted)
    return image

contact=Image.new('RGB',(1800,1500),'#EEF0F4'); d=ImageDraw.Draw(contact)
text(d,54,28,'开源工作台 · 三套界面方向',38,'#202A34')
text(d,56,82,'布局示意 / 示例文案，非实际App截图、模型回复或工具执行结果',20,'#5D6977')
for i,t in enumerate(THEMES):
    x=54+i*578
    text(d,x,133,f"{t['key']}  {t['name']}",30,'#25313E')
    text(d,x,179,t['tag'],18,'#5D6977')
    frame=phone(t)
    mask=Image.new('L',frame.size,0)
    ImageDraw.Draw(mask).rounded_rectangle((0,0,539,1189),radius=28,fill=255)
    contact.paste(frame,(x,219),mask)
    dd=ImageDraw.Draw(contact)
    rr(dd,(x-1,218,x+541,1410),28,None,'#CAD1DB',2)
    for j,key in enumerate(['bg','surface','ink','accent','soft']):
        xx=x+j*43
        dd.ellipse((xx,1430,xx+27,1457),fill=t[key],outline='#C6CDD6',width=1)
    text(dd,x+239,1429,'统一小字号 · 单层输入区',16,'#5D6977')
    frame.save(OUT/f"{t['key']}-{t['name']}.png")
contact.save(OUT/'UI方案对比.png')
print(OUT/'UI方案对比.png')
