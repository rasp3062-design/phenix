"""Иконка Phenix: зелёное пламя на чёрном. Рисует icon.png и phenix.ico (для Windows)."""
from PIL import Image, ImageDraw

BG, GREEN = (11, 11, 12, 255), (43, 217, 107, 255)
# Контуры в системе 108×108 (как у адаптивной иконки Android): M, затем кубические кривые (c1, c2, конец)
OUTER = [(54, 20), [(66, 34), (78, 45), (78, 61)], [(78, 75), (67, 86), (54, 86)], [(41, 86), (30, 75), (30, 61)],
         [(30, 51), (36, 44), (41, 37)], [(42, 46), (46, 51), (51, 52)], [(48, 41), (49, 30), (54, 20)]]
INNER = [(54, 57), [(61, 63), (63, 68), (63, 72)], [(63, 78), (59, 82), (54, 82)], [(49, 82), (45, 78), (45, 72)],
         [(45, 68), (47, 63), (54, 57)]]

def points(path, k, steps=40):
    pts, cur = [path[0]], path[0]
    for c1, c2, end in path[1:]:
        for i in range(1, steps + 1):
            t = i / steps; u = 1 - t
            pts.append((u**3*cur[0] + 3*u*u*t*c1[0] + 3*u*t*t*c2[0] + t**3*end[0],
                        u**3*cur[1] + 3*u*u*t*c1[1] + 3*u*t*t*c2[1] + t**3*end[1]))
        cur = end
    return [(x * k, y * k) for x, y in pts]

S = 1024; k = S / 108
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=BG)
d.polygon(points(OUTER, k), fill=GREEN)
d.polygon(points(INNER, k), fill=BG)
img.save("icon.png")
img.resize((256, 256), Image.LANCZOS).save("phenix.ico", sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
print("ok")
