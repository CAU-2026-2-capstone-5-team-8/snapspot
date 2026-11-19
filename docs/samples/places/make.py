"""중앙대 근처 장소 샘플(인스타 게시물 모양) 만들기. Pillow 필요.

    py make.py

가짜 화면이에요. 계정 이름과 본문은 지어낸 것이고, 가게 이름과 주소만 실제 장소(웹 검색으로 확인)예요.
사진 자리는 색 블록이라 실제 사진은 없어요. 브랜드 로고는 넣지 않았어요.
"""
from PIL import Image, ImageDraw, ImageFont
from pathlib import Path

W, H = 1080, 2398
FONT = "C:/Windows/Fonts/malgun.ttf"
BOLD = "C:/Windows/Fonts/malgunbd.ttf"

# (파일 이름, 가게 이름, 분류, 주소, 본문 줄들, 해시태그, 사진 색)
PLACES = [
    ("place-01", "토크 넌센스", "카페", "서울 동작구 흑석로8길 7",
     ["중앙대 정문 쪽 반지하 카페", "쑥라떼랑 말차 테린느 먹었어요", "반려견이랑 같이 갈 수 있대요"],
     "#흑석동카페 #중앙대카페 #쑥라떼", (196, 214, 176)),
    ("place-02", "페이브 흑석점", "베이커리 카페", "서울 동작구 서달로14가길 1",
     ["좌석이 넓어서 공부하기 좋았어요", "크림커피 추천", "학교에서 조금 떨어져서 한적해요"],
     "#흑석동 #베이커리카페 #공부카페", (232, 208, 176)),
    ("place-03", "터방내", "카페", "서울 동작구 흑석로 101-7",
     ["오래된 분위기 그대로인 지하 커피집", "테이블에서 커피를 내려 줘요", "옛날 감성 좋아하면 꼭"],
     "#중앙대앞 #노포카페 #흑석동", (200, 176, 152)),
    ("place-04", "흑석 커피", "카페", "서울 동작구 서달로14가길 5",
     ["야외석 있고 조용해요", "책 읽기 좋은 동네 카페", "마들렌이 맛있었어요"],
     "#흑석동카페 #조용한카페 #마들렌", (216, 200, 190)),
    ("place-05", "진상천 본점", "중식", "서울 동작구 흑석로 101-7",
     ["중대 앞에서 간짜장 먹었어요", "점심시간엔 줄이 길어요", "학생들 단골 중식당"],
     "#중앙대맛집 #간짜장 #흑석동맛집", (214, 152, 120)),
    ("place-06", "진미순대", "순댓국", "서울 동작구 서달로14나길 24-5",
     ["흑석시장 안 순댓국 노포", "국물이 진하고 든든해요", "식사 시간엔 기다릴 수 있어요"],
     "#흑석시장 #순댓국 #노포맛집", (190, 150, 130)),
    ("place-07", "필수", "술집", "서울 동작구 흑석역 3번 출구 근처",
     ["빈티지 인테리어 술집", "중앙대 학생들 사이에서 유명해요", "친구들이랑 모이기 좋아요"],
     "#흑석역술집 #빈티지 #중앙대회식", (150, 130, 170)),
]


def f(path, size):
    return ImageFont.truetype(path, size)


def wrap_center(d, text, font, cx, y, fill):
    w = d.textlength(text, font=font)
    d.text((cx - w / 2, y), text, font=font, fill=fill)


def make(name, title, kind, addr, lines, tags, color):
    img = Image.new("RGB", (W, H), (255, 255, 255))
    d = ImageDraw.Draw(img)

    # 상태 표시줄
    d.text((60, 40), "9:41", font=f(BOLD, 40), fill=(20, 20, 20))
    # 헤더: 동그란 프로필과 계정 이름
    d.ellipse((50, 160, 170, 280), fill=(225, 225, 225))
    d.text((200, 170), "sample_foodie", font=f(BOLD, 44), fill=(20, 20, 20))
    d.text((200, 228), f"{title} · 흑석동", font=f(FONT, 36), fill=(110, 110, 110))
    d.text((960, 175), "···", font=f(BOLD, 56), fill=(20, 20, 20))

    # 사진 자리(정사각형 색 블록)
    top = 340
    d.rectangle((0, top, W, top + W), fill=color)
    wrap_center(d, title, f(BOLD, 110), W / 2, top + W / 2 - 90, (255, 255, 255))
    wrap_center(d, kind, f(FONT, 56), W / 2, top + W / 2 + 60, (255, 255, 255))

    # 하트·댓글 아이콘 줄(글자로 대신)
    y = top + W + 40
    d.text((50, y), "♡   ○", font=f(FONT, 64), fill=(20, 20, 20))
    y += 120

    d.text((50, y), "좋아요 128개", font=f(BOLD, 42), fill=(20, 20, 20))
    y += 80
    # 본문: 위치 줄이 가게 이름과 동네를 알려 줘요
    d.text((50, y), "sample_foodie", font=f(BOLD, 42), fill=(20, 20, 20))
    y += 70
    d.text((50, y), f"위치 · {title}", font=f(BOLD, 42), fill=(20, 20, 20))
    y += 70
    d.text((50, y), addr, font=f(FONT, 38), fill=(90, 90, 90))
    y += 90
    for line in lines:
        d.text((50, y), line, font=f(FONT, 42), fill=(20, 20, 20))
        y += 66
    y += 20
    d.text((50, y), tags, font=f(FONT, 40), fill=(0, 90, 170))
    y += 100
    d.text((50, y), "댓글 12개 모두 보기", font=f(FONT, 38), fill=(120, 120, 120))

    # 견본 표시
    d.rectangle((0, H - 130, W, H), fill=(245, 245, 245))
    wrap_center(d, "SAMPLE · 시연용 견본", f(BOLD, 40), W / 2, H - 90, (130, 130, 130))

    out = Path(__file__).parent / f"{name}.png"
    img.save(out)
    return out


if __name__ == "__main__":
    for p in PLACES:
        print(make(*p))
