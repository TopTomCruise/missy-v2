"""票 #527：將近 50 MB、40 頁的虛構掃描檔（純雜訊照片），只在 runner 上產生。左上角黑方塊是頁碼。"""

import io
import os
import sys

from PIL import Image, ImageDraw

WIDTH, HEIGHT = 1240, 1754
PX = WIDTH / 210


def page(number, quality):
    image = Image.frombytes("L", (WIDTH, HEIGHT), os.urandom(WIDTH * HEIGHT)).point(lambda v: 128 + v // 2)
    draw = ImageDraw.Draw(image)
    draw.rectangle([0, 0, WIDTH, 24 * PX], fill=255)
    for slot in range(6):
        if number >> slot & 1:
            left = (10 + slot * 16) * PX
            draw.rectangle([left, 8 * PX, left + 10 * PX, 18 * PX], fill=0)
    buffer = io.BytesIO()
    image.save(buffer, "JPEG", quality=quality)
    return Image.open(buffer)


# 挑一個品質讓整份落在 44～49 MB。
for quality in range(95, 20, -3):
    pages = [page(number, quality) for number in range(1, 41)]
    pages[0].save(sys.argv[1], save_all=True, append_images=pages[1:], resolution=150, quality=quality)
    size = os.path.getsize(sys.argv[1])
    print("quality", quality, "bytes", size)
    if 44 * 1024 * 1024 <= size <= 49 * 1024 * 1024:
        break
else:
    sys.exit("沒有湊到目標大小")
