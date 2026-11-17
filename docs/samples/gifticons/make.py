"""Build 20 fake gifticon screens in six different layouts as one HTML page.

usage: python make2.py <photos dir> <out.html> [answers.tsv]
Each .phone element becomes one Figma frame (html_to_figma with cssSelector=.phone).
"""
import base64, datetime, io, random, sys
from PIL import Image

PHOTOS, OUT = sys.argv[1], sys.argv[2]
ANSWERS = sys.argv[3] if len(sys.argv) > 3 else None
TODAY = datetime.date(2026, 11, 14)
random.seed(11)

_cache = {}


def photo(name):
    if name not in _cache:
        im = Image.open(f'{PHOTOS}/{name}.jpg').convert('RGB')
        im.thumbnail((720, 720))
        buf = io.BytesIO(); im.save(buf, 'JPEG', quality=82)
        _cache[name] = 'data:image/jpeg;base64,' + base64.b64encode(buf.getvalue()).decode()
    return _cache[name]


def barcode(w=320, h=80, color='#111'):
    x, r = 0, []
    while x < w - 4:
        bw = random.choice([1, 2, 2, 3, 4]); gap = random.choice([1, 2, 2, 3])
        r.append(f'<rect x="{x}" y="0" width="{bw}" height="{h}" fill="{color}"/>'); x += bw + gap
    return f'<svg width="{w}" height="{h}" viewBox="0 0 {w} {h}">{"".join(r)}</svg>'


def vbarcode(w=70, h=300):
    y, r = 0, []
    while y < h - 4:
        bh = random.choice([1, 2, 2, 3, 4]); gap = random.choice([1, 2, 2, 3])
        r.append(f'<rect x="0" y="{y}" width="{w}" height="{bh}" fill="#111"/>'); y += bh + gap
    return f'<svg width="{w}" height="{h}" viewBox="0 0 {w} {h}">{"".join(r)}</svg>'


def qr(size=150, n=25):
    c = size / n; r = []
    def finder(x0, y0):
        return (f'<rect x="{x0*c}" y="{y0*c}" width="{7*c}" height="{7*c}" fill="#111"/>'
                f'<rect x="{(x0+1)*c}" y="{(y0+1)*c}" width="{5*c}" height="{5*c}" fill="#fff"/>'
                f'<rect x="{(x0+2)*c}" y="{(y0+2)*c}" width="{3*c}" height="{3*c}" fill="#111"/>')
    for yy in range(n):
        for xx in range(n):
            if (xx < 8 and yy < 8) or (xx > n - 9 and yy < 8) or (xx < 8 and yy > n - 9):
                continue
            if random.random() < 0.48:
                r.append(f'<rect x="{xx*c:.2f}" y="{yy*c:.2f}" width="{c:.2f}" height="{c:.2f}" fill="#111"/>')
    return (f'<svg width="{size}" height="{size}" viewBox="0 0 {size} {size}"><rect width="{size}" height="{size}" fill="#fff"/>'
            + finder(0, 0) + finder(n - 7, 0) + finder(0, n - 7) + ''.join(r) + '</svg>')


def code_digits(groups=3):
    return ' '.join(f'{random.randint(0, 9999):04d}' for _ in range(groups))


# brand, product, kind(교환권/금액권), expiry, where, photo, brand color, layout, sender, message
C = [
 ('스타벅스', '아이스 카페 아메리카노 Tall', '교환권', '2026.11.16', '전국 스타벅스 매장 (일부 매장 제외)', 'americano', '#1e6b4f', 1, '정윤', '발표 끝나면 한 잔 해 ☕'),
 ('투썸플레이스', '스트로베리 초콜릿 생크림', '교환권', '2026.12.31', '투썸플레이스 전 매장', 'cake', '#b8202f', 2, '', ''),
 ('메가MGC커피', '(ICE)메가리카노', '교환권', '2026.11.15', '전국 메가MGC커피 매장', 'americano', '#e0a800', 4, '준호', '내일까지래! 얼른 써'),
 ('배스킨라빈스', '파인트 아이스크림', '교환권', '2027.01.20', '배스킨라빈스 전 매장 (공항·휴게소 제외)', 'icecream', '#e0457b', 3, '민지', '생일 축하해 🎂'),
 ('CU', '모바일 금액권 5,000원', '금액권', '2027.05.14', '전국 CU 편의점', 'cvs', '#6f2c91', 5, '', ''),
 ('올리브영', '기프트카드 30,000원', '금액권', '2027.11.13', '올리브영 전 매장 · 온라인몰', 'cosmetics', '#7ab800', 6, '수아', '고생 많았어!'),
 ('이디야커피', '카페라떼 (R)', '교환권', '2026.11.17', '이디야커피 전 매장', 'latte', '#1f3a7a', 4, '현우', '오늘도 수고했어'),
 ('컴포즈커피', '아메리카노 (ICE)', '교환권', '2027.02.28', '전국 컴포즈커피 매장', 'americano', '#333333', 5, '', ''),
 ('빽다방', '아이스 바닐라라떼', '교환권', '2026.11.14', '빽다방 전 매장', 'vanillalatte', '#f2b600', 1, '도윤', '오늘까지야 꼭 써!'),
 ('파리바게뜨', '모바일 금액권 10,000원', '금액권', '2027.03.31', '파리바게뜨 전 매장', 'bread', '#0b3d91', 3, '', ''),
 ('GS25', '모바일 상품권 3,000원', '금액권', '2026.12.20', '전국 GS25 (일부 점포 제외)', 'cvs', '#00a0e2', 2, '', ''),
 ('세븐일레븐', '바나나맛 우유 240ml', '교환권', '2026.11.10', '전국 세븐일레븐', 'bananamilk', '#ef7d00', 6, '서진', '목 마를 때 마셔'),
 ('맥도날드', '빅맥 세트', '교환권', '2027.01.05', '맥도날드 전 매장 (맥딜리버리 제외)', 'burgerset', '#da291c', 4, '재민', '점심 내가 쏜다 🍔'),
 ('버거킹', '와퍼 세트', '교환권', '2026.11.17', '버거킹 전 매장', 'burger2', '#d62300', 3, '', ''),
 ('BBQ', '황금올리브치킨 + 콜라 1.25L', '교환권', '2026.12.24', 'BBQ 전 매장 (배달 가능)', 'chicken', '#c8102e', 1, '엄마', '크리스마스에 먹어'),
 ('교촌치킨', '허니콤보 + 콜라 1.25L', '교환권', '2027.02.14', '교촌치킨 전 매장', 'honeychicken', '#a6192e', 6, '', ''),
 ('공차', '블랙 밀크티 + 펄 (L)', '교환권', '2026.11.30', '공차 전 매장', 'bubbletea', '#a6192e', 2, '', ''),
 ('할리스', '바닐라 딜라이트 (ICE)', '교환권', '2027.04.10', '할리스 전 매장', 'vanillalatte', '#c8102e', 5, '', ''),
 ('뚜레쥬르', '모바일 금액권 20,000원', '금액권', '2027.06.30', '뚜레쥬르 전 매장', 'bread', '#00704a', 4, '이안', '빵 좋아하잖아 🥐'),
 ('설빙', '인절미 설빙', '교환권', '2026.11.16', '설빙 전 매장', 'bingsu', '#9b7b5b', 1, '하늘', '시험 끝 기념 🍧'),
]


def dday(exp):
    left = (datetime.date(*map(int, exp.split('.'))) - TODAY).days
    return left, ('기간 만료' if left < 0 else 'D-DAY' if left == 0 else f'D-{left}')


def status(t, fg='#111', bg='transparent', batt=None):
    batt = batt or random.randint(23, 98)
    return (f'<div class="sb" style="color:{fg};background:{bg}"><span>{t}</span>'
            f'<span class="sbr"><span>LTE</span><span class="sig">●●●●</span><span>{batt}%</span></span></div>')


def badge(left, label, dark=False):
    cls = 'urg' if left <= 3 else ('dk' if dark else 'nm')
    return f'<span class="bd {cls}">{label}</span>'


# ---- six layouts ---------------------------------------------------------------

def L1(c, t):  # light gift-box detail with full-bleed photo
    b, p, k, exp, wh, ph, col, _, snd, msg = c; left, dd = dday(exp)
    return f'''<div class="phone l1">{status(t)}
<div class="l1top"><span class="chev">‹</span><b>선물 상세</b><span class="dots">⋯</span></div>
<div class="l1img" style="background-image:url({photo(ph)})"></div>
<div class="l1body">
 <div class="l1from"><span class="av">{snd[0]}</span><span><b>{snd}</b>님이 보낸 선물</span></div>
 <div class="l1msg">“{msg}”</div>
 <div class="l1brand">{b}</div><div class="l1name">{p}</div>
 <div class="l1bar">{barcode(330, 76)}<div class="l1num">{code_digits()}</div></div>
 <div class="l1row"><span>유효기간</span><b>{exp} 까지</b>{badge(left, dd)}</div>
 <div class="l1row"><span>사용처</span><b>{wh}</b></div>
</div>
<div class="l1btns"><div class="g">기간연장</div><div class="p">사용하기</div></div>
<div class="tiny">SAMPLE · 시연용 견본이에요</div><div class="hb"></div></div>'''


def L2(c, t):  # brand colour header coupon with table
    b, p, k, exp, wh, ph, col, *_ = c; left, dd = dday(exp)
    return f'''<div class="phone l2">{status(t, '#fff', col)}
<div class="l2head" style="background:{col}"><div class="l2b">{b}</div><div class="l2k">모바일 {k}</div></div>
<div class="l2card">
 <div class="l2img" style="background-image:url({photo(ph)})"></div>
 <div class="l2name">{p}</div>
 <div class="l2bar">{barcode(320, 70)}<div class="l2num">{code_digits()}</div></div>
 <table class="l2tb">
  <tr><th>교환처</th><td>{wh}</td></tr>
  <tr><th>유효기간</th><td>~ {exp} {badge(left, dd)}</td></tr>
  <tr><th>주문번호</th><td>{random.randint(10**9, 10**10 - 1)}</td></tr>
 </table>
 <div class="l2s">SAMPLE · 시연용 견본이에요 · 실제로 쓸 수 없어요</div>
</div><div class="hb"></div></div>'''


def L3(c, t):  # dark wallet
    b, p, k, exp, wh, ph, col, *_ = c; left, dd = dday(exp)
    return f'''<div class="phone l3">{status(t, '#eee')}
<div class="l3top"><span class="chev w">‹</span><span>내 쿠폰함</span><span class="l3pill">{k}</span></div>
<div class="l3card">
 <div class="l3row"><div class="l3img" style="background-image:url({photo(ph)})"></div>
  <div class="l3info"><div class="l3b">{b}</div><div class="l3n">{p}</div><div class="l3d">{badge(left, dd, True)}</div></div></div>
 <div class="l3panel">{barcode(310, 86)}<div class="l3num">{code_digits()}</div></div>
 <div class="l3meta"><div><span>유효기간</span>{exp.replace('.', '-')} 23:59 까지</div><div><span>사용처</span>{wh}</div></div>
</div>
<div class="l3warn">화면 밝기를 최대로 올리고 매장 직원에게 보여주세요.</div>
<div class="l3btn">사용 완료로 표시</div>
<div class="tiny w">SAMPLE · 시연용 견본이에요</div><div class="hb w"></div></div>'''


def L4(c, t):  # chat room with a gift bubble
    b, p, k, exp, wh, ph, col, _, snd, msg = c; left, dd = dday(exp)
    return f'''<div class="phone l4">{status(t)}
<div class="l4top"><span class="chev">‹</span><b>{snd}</b><span class="l4c">2</span><span class="dots">☰</span></div>
<div class="l4day">2026년 11월 {random.randint(1, 13)}일</div>
<div class="l4me"><div class="bub me">오 진짜?</div></div>
<div class="l4you"><span class="av2">{snd[0]}</span><div>
 <div class="l4nm">{snd}</div>
 <div class="l4gift">
  <div class="l4gh">🎁 선물이 도착했어요</div>
  <div class="l4gi" style="background-image:url({photo(ph)})"></div>
  <div class="l4gb">{b}</div><div class="l4gn">{p}</div>
  <div class="l4ge">유효기간 ~{exp}</div>
  <div class="l4gbtn">선물 확인하기</div>
 </div>
 <div class="bub you">{msg}</div></div></div>
<div class="l4me"><div class="bub me">고마워!! 잘 쓸게 🙏</div></div>
<div class="l4in"><span>+</span><div>메시지 입력</div><span>#</span></div>
<div class="tiny">SAMPLE · 시연용 견본이에요</div><div class="hb"></div></div>'''


def L5(c, t):  # saved coupon image (no phone chrome), ticket with QR
    b, p, k, exp, wh, ph, col, *_ = c; left, dd = dday(exp)
    num = code_digits(4)
    return f'''<div class="phone l5" style="background:{col}">
<div class="l5t">
 <div class="l5h"><span class="l5b">{b}</span><span class="l5k">{k}</span></div>
 <div class="l5img" style="background-image:url({photo(ph)})"></div>
 <div class="l5n">{p}</div>
 <div class="l5cut"><span class="nl" style="background:{col}"></span><span class="nr" style="background:{col}"></span></div>
 <div class="l5q">{qr(170)}<div class="l5qn">{num}</div></div>
 <div class="l5m"><div><span>유효기간</span>{exp}</div><div><span>교환처</span>{wh}</div></div>
 <div class="l5s">SAMPLE · 이 쿠폰은 시연용 견본이에요</div>
</div></div>'''


def L6(c, t):  # photo top half, bottom sheet, vertical barcode
    b, p, k, exp, wh, ph, col, _, snd, msg = c; left, dd = dday(exp)
    who = f'<div class="l6who">From. {snd} · {msg}</div>' if snd else ''
    return f'''<div class="phone l6"><div class="l6img" style="background-image:url({photo(ph)})">{status(t, '#fff')}
 <div class="l6x">✕</div></div>
<div class="l6sheet">
 <div class="l6tag" style="color:{col};border-color:{col}">사용 가능</div>
 <div class="l6b">{b}</div><div class="l6n">{p}</div>{who}
 <div class="l6grid">
  <div class="l6v">{vbarcode(64, 250)}</div>
  <div class="l6info">
   <div class="l6l">쿠폰번호</div><div class="l6val num">{code_digits()}</div>
   <div class="l6l">유효기간</div><div class="l6val">{exp} {badge(left, dd)}</div>
   <div class="l6l">사용처</div><div class="l6val">{wh}</div>
  </div></div>
 <div class="l6s">SAMPLE · 시연용 견본이에요 · 실제로 쓸 수 없어요</div>
</div><div class="hb"></div></div>'''


LAYOUTS = {1: L1, 2: L2, 3: L3, 4: L4, 5: L5, 6: L6}

CSS = '''
* { box-sizing: border-box; margin: 0; padding: 0; }
body { background: #ccc; display: flex; flex-wrap: wrap; gap: 40px; padding: 40px; }
svg { display: block; }
.phone { width: 412px; height: 915px; position: relative; overflow: hidden; flex: none; font-family: "Noto Sans KR"; color: #111; letter-spacing: -0.2px; background: #fff; }
.sb { height: 32px; display: flex; justify-content: space-between; align-items: center; padding: 0 18px; font-size: 13px; font-weight: 500; }
.sbr { display: flex; gap: 6px; font-size: 12px; }
.sig { letter-spacing: -2px; font-size: 9px; }
.hb { position: absolute; bottom: 8px; left: 151px; width: 110px; height: 4px; border-radius: 2px; background: #111; }
.hb.w { background: #eee; }
.tiny { position: absolute; bottom: 20px; width: 100%; text-align: center; font-size: 11px; color: #aaa; }
.tiny.w { color: #666; }
.chev { font-size: 30px; line-height: 1; width: 24px; }
.chev.w { color: #eee; }
.dots { margin-left: auto; font-size: 18px; color: #555; }
.bd { display: inline-block; border-radius: 5px; padding: 0 6px; font-size: 12px; font-weight: 700; line-height: 20px; margin-left: 6px; color: #fff; }
.bd.nm { background: #333; } .bd.dk { background: #444; } .bd.urg { background: #e5484d; }

/* L1 */
.l1 { background: #fff; }
.l1top { height: 48px; display: flex; align-items: center; gap: 10px; padding: 0 16px; font-size: 17px; }
.l1img { height: 300px; background-size: cover; background-position: center; }
.l1body { padding: 16px 22px 0; }
.l1from { display: flex; align-items: center; gap: 8px; font-size: 14px; color: #444; }
.av { width: 26px; height: 26px; border-radius: 13px; background: #ffd54f; display: flex; align-items: center; justify-content: center; font-size: 12px; font-weight: 700; }
.l1msg { margin: 8px 0 12px; font-size: 15px; color: #333; }
.l1brand { font-size: 13px; color: #888; }
.l1name { font-size: 22px; font-weight: 700; }
.l1bar { margin: 14px 0 10px; display: flex; flex-direction: column; align-items: center; }
.l1num { margin-top: 6px; font-size: 17px; letter-spacing: 3px; font-weight: 500; }
.l1row { display: flex; align-items: center; font-size: 14px; line-height: 26px; }
.l1row span:first-child { width: 72px; color: #999; }
.l1row b { font-weight: 500; }
.l1btns { position: absolute; bottom: 44px; left: 18px; right: 18px; display: flex; gap: 10px; }
.l1btns div { flex: 1; height: 50px; border-radius: 10px; display: flex; align-items: center; justify-content: center; font-weight: 700; font-size: 15px; }
.l1btns .g { background: #f0f0f0; } .l1btns .p { background: #ffe14d; flex: 2; }

/* L2 */
.l2 { background: #f4f4f4; font-family: "Gothic A1"; }
.l2head { height: 92px; color: #fff; padding: 12px 22px; }
.l2b { font-size: 26px; font-weight: 800; } .l2k { font-size: 13px; opacity: .85; }
.l2card { margin: -12px 16px 0; background: #fff; border-radius: 14px; box-shadow: 0 4px 16px rgba(0,0,0,.08); padding: 16px 0 14px; }
.l2img { margin: 0 16px; height: 230px; border-radius: 10px; background-size: cover; background-position: center; }
.l2name { text-align: center; font-size: 20px; font-weight: 700; margin: 12px 16px 4px; }
.l2bar { display: flex; flex-direction: column; align-items: center; padding: 8px 0; }
.l2num { margin-top: 6px; font-size: 17px; letter-spacing: 4px; font-weight: 600; }
.l2tb { width: 348px; margin: 6px 16px 0; border-collapse: collapse; font-size: 13px; }
.l2tb th { width: 72px; text-align: left; color: #888; font-weight: 400; padding: 8px 0; border-top: 1px solid #eee; vertical-align: top; }
.l2tb td { padding: 8px 0; border-top: 1px solid #eee; }
.l2s { margin: 10px 16px 0; text-align: center; font-size: 11px; color: #999; background: #f6f6f6; border-radius: 6px; padding: 6px; }

/* L3 dark */
.l3 { background: #121214; color: #eee; font-family: "IBM Plex Sans KR"; }
.l3top { height: 52px; display: flex; align-items: center; gap: 10px; padding: 0 16px; font-size: 17px; font-weight: 600; }
.l3pill { margin-left: auto; font-size: 12px; border: 1px solid #555; border-radius: 12px; padding: 2px 10px; color: #bbb; }
.l3card { margin: 10px 16px 0; background: #1e1e22; border-radius: 18px; padding: 18px; }
.l3row { display: flex; gap: 14px; }
.l3img { width: 112px; height: 112px; border-radius: 14px; background-size: cover; background-position: center; flex: none; }
.l3info { display: flex; flex-direction: column; justify-content: center; }
.l3b { font-size: 14px; color: #aaa; } .l3n { font-size: 20px; font-weight: 700; margin: 2px 0 8px; }
.l3d .bd { margin-left: 0; }
.l3panel { margin-top: 18px; background: #fff; border-radius: 12px; padding: 16px 0 12px; display: flex; flex-direction: column; align-items: center; color: #111; }
.l3num { margin-top: 8px; font-size: 18px; letter-spacing: 4px; font-weight: 600; }
.l3meta { margin-top: 14px; font-size: 13px; line-height: 24px; color: #ccc; }
.l3meta span { display: inline-block; width: 66px; color: #888; }
.l3warn { margin: 16px 20px 0; font-size: 12px; color: #888; }
.l3btn { position: absolute; bottom: 48px; left: 16px; right: 16px; height: 52px; border-radius: 12px; background: #2c2c32; display: flex; align-items: center; justify-content: center; font-weight: 600; }

/* L4 chat */
.l4 { background: #e9e6f2; font-family: "Noto Sans KR"; }
.l4top { height: 50px; display: flex; align-items: center; gap: 8px; padding: 0 14px; font-size: 16px; background: #e9e6f2; }
.l4c { color: #888; font-size: 14px; }
.l4day { margin: 8px auto; width: 150px; text-align: center; font-size: 11px; color: #fff; background: rgba(0,0,0,.25); border-radius: 10px; padding: 3px 0; }
.l4me { display: flex; justify-content: flex-end; padding: 4px 14px; }
.l4you { display: flex; gap: 8px; padding: 6px 14px; }
.av2 { width: 38px; height: 38px; border-radius: 15px; background: #9fa8da; color: #fff; display: flex; align-items: center; justify-content: center; font-weight: 700; flex: none; }
.l4nm { font-size: 12px; color: #555; margin-bottom: 4px; }
.bub { display: inline-block; max-width: 250px; font-size: 14px; padding: 8px 12px; border-radius: 14px; }
.bub.me { background: #fff27a; } .bub.you { background: #fff; margin-top: 6px; }
.l4gift { width: 246px; background: #fff; border-radius: 14px; overflow: hidden; }
.l4gh { font-size: 13px; font-weight: 700; padding: 10px 12px; background: #f7f4ff; }
.l4gi { height: 170px; background-size: cover; background-position: center; }
.l4gb { font-size: 12px; color: #888; padding: 10px 12px 0; }
.l4gn { font-size: 15px; font-weight: 700; padding: 0 12px; }
.l4ge { font-size: 12px; color: #666; padding: 4px 12px 0; }
.l4gbtn { margin: 10px 12px 12px; height: 36px; border-radius: 8px; background: #f0f0f0; display: flex; align-items: center; justify-content: center; font-size: 13px; font-weight: 600; }
.l4in { position: absolute; bottom: 36px; left: 0; right: 0; height: 52px; background: #fff; display: flex; align-items: center; gap: 10px; padding: 0 14px; color: #999; font-size: 20px; }
.l4in div { flex: 1; height: 36px; border-radius: 18px; background: #f2f2f2; font-size: 14px; display: flex; align-items: center; padding: 0 14px; }

/* L5 saved coupon image */
.l5 { display: flex; align-items: center; justify-content: center; font-family: "Gothic A1"; }
.l5t { width: 352px; background: #fff; border-radius: 18px; padding: 20px 0 16px; box-shadow: 0 10px 30px rgba(0,0,0,.2); }
.l5h { display: flex; justify-content: space-between; align-items: center; padding: 0 22px; }
.l5b { font-size: 22px; font-weight: 900; } .l5k { font-size: 12px; border: 1px solid #ccc; border-radius: 10px; padding: 1px 8px; color: #666; }
.l5img { margin: 14px 22px 0; height: 200px; border-radius: 10px; background-size: cover; background-position: center; }
.l5n { padding: 12px 22px 0; font-size: 19px; font-weight: 700; }
.l5cut { position: relative; margin: 16px 0; border-top: 2px dashed #ddd; }
.nl, .nr { position: absolute; top: -13px; width: 24px; height: 24px; border-radius: 12px; }
.nl { left: -12px; } .nr { right: -12px; }
.l5q { display: flex; flex-direction: column; align-items: center; }
.l5qn { margin-top: 8px; font-size: 15px; letter-spacing: 2px; font-weight: 600; }
.l5m { padding: 12px 22px 0; font-size: 13px; line-height: 22px; }
.l5m span { display: inline-block; width: 62px; color: #999; }
.l5s { margin-top: 10px; text-align: center; font-size: 10px; color: #aaa; }

/* L6 */
.l6 { background: #fff; font-family: "IBM Plex Sans KR"; }
.l6img { height: 360px; background-size: cover; background-position: center; position: relative; }
.l6img .sb { background: linear-gradient(rgba(0,0,0,.35), rgba(0,0,0,0)); }
.l6x { position: absolute; top: 40px; right: 16px; width: 34px; height: 34px; border-radius: 17px; background: rgba(0,0,0,.4); color: #fff; display: flex; align-items: center; justify-content: center; font-size: 15px; }
.l6sheet { position: absolute; top: 330px; left: 0; right: 0; bottom: 0; background: #fff; border-radius: 24px 24px 0 0; padding: 22px 24px; }
.l6tag { display: inline-block; font-size: 12px; font-weight: 600; border: 1.5px solid; border-radius: 12px; padding: 1px 10px; }
.l6b { margin-top: 10px; font-size: 14px; color: #777; } .l6n { font-size: 23px; font-weight: 700; }
.l6who { margin-top: 6px; font-size: 13px; color: #888; }
.l6grid { display: flex; gap: 22px; margin-top: 18px; }
.l6v { padding: 6px; border: 1px solid #eee; border-radius: 8px; }
.l6info { flex: 1; }
.l6l { font-size: 12px; color: #999; margin-top: 10px; } .l6l:first-child { margin-top: 0; }
.l6val { font-size: 14px; font-weight: 500; margin-top: 2px; }
.l6val.num { font-size: 16px; letter-spacing: 2px; font-weight: 600; }
.l6val .bd { margin-left: 4px; }
.l6s { position: absolute; bottom: 26px; left: 24px; right: 24px; text-align: center; font-size: 11px; color: #aaa; }
'''

phones, rows = [], ['file\tbrand\tbenefit\texpiresAt\tdday(2026-11-14)\tlayout']
NAMES = {1: '선물상세', 2: '브랜드쿠폰', 3: '다크쿠폰함', 4: '채팅방', 5: '저장이미지(QR)', 6: '바텀시트'}
for i, c in enumerate(C, 1):
    t = f'{random.randint(7, 23)}:{random.randint(0, 59):02d}'
    phones.append(LAYOUTS[c[7]](c, t))
    rows.append(f'gifticon-{i:02d}.png\t{c[0]}\t{c[1]}\t{c[3].replace(".", "-")}\t{dday(c[3])[1]}\t{NAMES[c[7]]}')

html = ('<!doctype html><html><head><meta charset="utf-8"><title>SnapSpot gifticon samples</title><style>' + CSS +
        '</style></head><body>' + ''.join(phones) + '</body></html>')
open(OUT, 'w', encoding='utf-8').write(html)
if ANSWERS:
    open(ANSWERS, 'w', encoding='utf-8', newline='\n').write('\n'.join(rows) + '\n')
print(len(html), 'bytes')
