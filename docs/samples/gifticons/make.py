import random, sys
out = sys.argv[1]
random.seed(7)


def bars(w=300, h=72):
    x, r = 0, []
    while x < w - 4:
        bw = random.choice([1, 2, 2, 3, 4]); gap = random.choice([1, 2, 2, 3])
        r.append(f'<rect x="{x}" y="0" width="{bw}" height="{h}" fill="#111"/>'); x += bw + gap
    return f'<svg width="{w}" height="{h}" viewBox="0 0 {w} {h}">{"".join(r)}</svg>'


ART = {
 'cup': '<svg width="150" height="190" viewBox="0 0 150 190"><ellipse cx="75" cy="180" rx="60" ry="8" fill="#000" opacity=".12"/><path d="M25 40 L125 40 L112 175 L38 175 Z" fill="#fff"/><rect x="18" y="28" width="114" height="18" rx="9" fill="#f1ede7"/><path d="M31 85 L119 85 L115 128 L35 128 Z" fill="{c}"/><circle cx="75" cy="106" r="15" fill="#fff" opacity=".9"/></svg>',
 'ice': '<svg width="150" height="190" viewBox="0 0 150 190"><ellipse cx="75" cy="180" rx="60" ry="8" fill="#000" opacity=".12"/><path d="M28 80 L122 80 L112 175 L38 175 Z" fill="#fff"/><rect x="22" y="68" width="106" height="18" rx="6" fill="{c}"/><circle cx="55" cy="58" r="22" fill="#f7c6d9"/><circle cx="95" cy="58" r="22" fill="#c9a27e"/><circle cx="75" cy="38" r="22" fill="#fff4d6"/><text x="75" y="135" text-anchor="middle" font-size="16" font-weight="700" fill="{c}">{label}</text></svg>',
 'cake': '<svg width="170" height="170" viewBox="0 0 170 170"><ellipse cx="85" cy="155" rx="70" ry="9" fill="#000" opacity=".12"/><path d="M20 80 L150 60 L150 145 L20 145 Z" fill="#fff8f0"/><path d="M20 80 L150 60 L150 75 L20 95 Z" fill="#6b3f2a"/><path d="M20 110 L150 100 L150 112 L20 122 Z" fill="#6b3f2a"/><circle cx="60" cy="62" r="13" fill="#e2404f"/><circle cx="100" cy="55" r="13" fill="#e2404f"/></svg>',
 'meal': '<svg width="190" height="170" viewBox="0 0 190 170"><ellipse cx="95" cy="160" rx="80" ry="8" fill="#000" opacity=".12"/><rect x="18" y="70" width="100" height="85" rx="8" fill="{c}"/><rect x="18" y="70" width="100" height="16" fill="#000" opacity=".15"/><path d="M128 60 L172 60 L166 155 L134 155 Z" fill="#fff"/><path d="M130 85 L170 85 L166 155 L134 155 Z" fill="{c}"/><rect x="146" y="30" width="6" height="40" rx="3" fill="#333"/><ellipse cx="68" cy="58" rx="46" ry="22" fill="#e9a94d"/><rect x="24" y="56" width="88" height="10" rx="4" fill="#7a3e1d"/></svg>',
 'drink': '<svg width="150" height="190" viewBox="0 0 150 190"><ellipse cx="75" cy="180" rx="55" ry="8" fill="#000" opacity=".12"/><rect x="84" y="4" width="9" height="60" rx="4" fill="{c}"/><path d="M30 45 L120 45 L110 175 L40 175 Z" fill="#fff"/><path d="M34 80 L116 80 L110 175 L40 175 Z" fill="{c}" opacity=".8"/><circle cx="58" cy="158" r="6" fill="#333"/><circle cx="76" cy="162" r="6" fill="#333"/><circle cx="94" cy="157" r="6" fill="#333"/><rect x="24" y="36" width="102" height="14" rx="7" fill="#f1ede7"/></svg>',
 'card': '<svg width="220" height="140" viewBox="0 0 220 140"><rect x="6" y="10" width="208" height="124" rx="14" fill="#000" opacity=".1"/><rect x="0" y="0" width="208" height="124" rx="14" fill="{c}"/><rect x="18" y="22" width="34" height="26" rx="5" fill="#fff" opacity=".7"/><text x="18" y="100" font-size="26" font-weight="800" fill="#fff">{amt}</text></svg>',
}

S = [
 dict(style='A', brand='스타벅스', name='카페 아메리카노 Tall', kind='교환권', exp='2026.11.16', dday='D-2', where='전국 스타벅스 매장 (일부 매장 제외)', art='cup', c='#1e6b4f', bg='#e7efe9', sender='정', msg='발표 준비 화이팅 ☕', num='9182 7364 5501', order='2611 0412 0031', time='9:41'),
 dict(style='B', brand='투썸플레이스', name='스트로베리 초콜릿 생크림', kind='교환권', exp='2026.12.31', dday='D-47', where='투썸플레이스 전 매장', art='cake', c='#b8202f', bg='#fbeaea', num='7720 4419 3086', order='TS-2611-88412', time='14:05'),
 dict(style='B', brand='메가MGC커피', name='(ICE)아메리카노', kind='교환권', exp='2026.11.15', dday='D-1', where='전국 메가MGC커피 매장', art='cup', c='#e0a800', bg='#fff7d1', num='8841 2093 5517', order='MG-2611-10027', time='18:22'),
 dict(style='A', brand='배스킨라빈스', name='파인트 아이스크림', kind='교환권', exp='2027.01.20', dday='D-67', where='배스킨라빈스 전 매장 (공항·휴게소 제외)', art='ice', c='#e0457b', bg='#fde9f1', label='PINT', sender='민', msg='생일 축하해 🎂', num='6610 3358 9902', order='2611 0398 2210', time='11:08'),
 dict(style='B', brand='CU', name='모바일 금액권 5,000원', kind='금액권', exp='2027.05.14', dday='D-181', where='전국 CU 편의점', art='card', c='#6f2c91', bg='#f1e8f6', amt='5,000원', num='4402 1187 6623', order='CU-2611-55190', time='20:47'),
 dict(style='A', brand='올리브영', name='기프트카드 10,000원', kind='금액권', exp='2027.11.13', dday='D-364', where='올리브영 전 매장 · 온라인몰', art='card', c='#7ab800', bg='#eef6e0', amt='10,000원', sender='수', msg='고생 많았어!', num='5039 7781 2046', order='2611 0455 9173', time='16:30'),
]

import datetime
TODAY = datetime.date(2026, 11, 14)
# (style, brand, name, kind, exp, where, art, color, hero bg, extra)
MORE = [
 ('A', '이디야커피', '카페라떼 (R)', '교환권', '2026.11.17', '이디야커피 전 매장', 'cup', '#1f3a7a', '#e6ebf6', dict(sender='현', msg='수고했어 👏')),
 ('B', '컴포즈커피', '아이스 아메리카노', '교환권', '2027.02.28', '전국 컴포즈커피 매장', 'cup', '#2b2b2b', '#eeeeee', {}),
 ('A', '빽다방', '앗!메리카노 (ICE)', '교환권', '2026.11.14', '빽다방 전 매장', 'cup', '#f2b600', '#fff6d6', dict(sender='도', msg='오늘까지래 얼른 써!')),
 ('B', '파리바게뜨', '모바일 금액권 10,000원', '금액권', '2027.03.31', '파리바게뜨 전 매장', 'card', '#0b3d91', '#e5ecf7', dict(amt='10,000원')),
 ('A', 'GS25', '모바일 상품권 3,000원', '금액권', '2026.12.20', '전국 GS25 (일부 점포 제외)', 'card', '#00a0e2', '#e1f4fb', dict(amt='3,000원', sender='윤', msg='간식 사 먹어')),
 ('B', '세븐일레븐', '바나나맛 우유 240ml', '교환권', '2026.11.10', '전국 세븐일레븐', 'drink', '#ef7d00', '#fdeedd', {}),
 ('A', '맥도날드', '빅맥 세트', '교환권', '2027.01.05', '맥도날드 전 매장 (맥딜리버리 제외)', 'meal', '#da291c', '#fde8e6', dict(sender='재', msg='점심 내가 쏜다 🍔')),
 ('B', '버거킹', '와퍼 세트', '교환권', '2026.11.17', '버거킹 전 매장', 'meal', '#d62300', '#fbe9e4', {}),
 ('A', 'BBQ', '황금올리브치킨 + 콜라 1.25L', '교환권', '2026.12.24', 'BBQ 전 매장 (배달 가능)', 'meal', '#c8102e', '#fbe7ea', dict(sender='엄', msg='크리스마스에 먹어')),
 ('B', '교촌치킨', '허니콤보 + 콜라 1.25L', '교환권', '2027.02.14', '교촌치킨 전 매장', 'meal', '#a6192e', '#f8e7e9', {}),
 ('A', '공차', '블랙 밀크티 + 펄 (L)', '교환권', '2026.11.30', '공차 전 매장', 'drink', '#a6192e', '#f6e8ea', dict(sender='서', msg='시험 끝난 기념 🧋')),
 ('B', '할리스', '바닐라 딜라이트 (R)', '교환권', '2027.04.10', '할리스 전 매장', 'cup', '#c8102e', '#fbe8ea', {}),
 ('A', '뚜레쥬르', '모바일 금액권 20,000원', '금액권', '2027.06.30', '뚜레쥬르 전 매장', 'card', '#00704a', '#e3f2ec', dict(amt='20,000원', sender='이', msg='빵 좋아하잖아 🥐')),
 ('B', '설빙', '인절미 설빙', '교환권', '2026.11.16', '설빙 전 매장', 'ice', '#9b7b5b', '#f4eee8', {}),
]
nums = iter(['3305 1188 4720', '2219 6604 8813', '1047 5592 3368', '6681 0273 4495', '7716 2208 9931', '4472 8810 2259',
             '5590 3127 6684', '8823 4471 0056', '3398 5506 1742', '9025 6634 8817', '2286 4419 7703', '6170 9952 3348',
             '1873 3360 5529', '4458 0091 6627'])
for k, (st, b, n, kind, exp, wh, a, c, bg, ex) in enumerate(MORE):
    d = dict(style=st, brand=b, name=n, kind=kind, exp=exp, where=wh, art=a, c=c, bg=bg, num=next(nums),
             order=(f'2611 {1000 + k * 37:04d} {k * 913 % 10000:04d}' if st == 'A' else f'GF-2611-{30000 + k * 211}'),
             time=f'{(8 + k * 3) % 24}:{(k * 17) % 60:02d}', sender='친', msg='선물이야 🎁')
    d.update(ex)
    S.append(d)

for s in S:
    left = (datetime.date(*map(int, s['exp'].split('.'))) - TODAY).days
    s['dday'] = '기간 만료' if left < 0 else ('D-DAY' if left == 0 else f'D-{left}')


def art(s):
    return ART[s['art']].replace('{c}', s['c']).replace('{amt}', s.get('amt', '')).replace('{label}', s.get('label', ''))


def status(t, bg='#fff', fg='#111'):
    return (f'<div class="status" style="background:{bg};color:{fg}"><span>{t}</span>'
            f'<span class="r">●●● <span class="bat" style="border-color:{fg}"></span></span></div>')


def phone(i, s):
    urgent = s['dday'] in ('D-DAY', 'D-1', 'D-2', 'D-3', '기간 만료')
    dd = f'<span class="dd{" u" if urgent else ""}">{s["dday"]}</span>'
    if s['style'] == 'A':
        body = f'''{status(s['time'])}
<div class="top"><svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#111" stroke-width="2.2" stroke-linecap="round"><path d="M15 5l-7 7 7 7"/></svg>받은 선물</div>
<div class="cardA">
 <div class="hero" style="background:{s['bg']}"><span class="chip">{s['kind']}</span>{art(s)}</div>
 <div class="pad">
  <div class="msgrow"><span class="av">{s['sender']}</span><span class="bub">{s['msg']}</span></div>
  <div class="brand">{s['brand']}</div><div class="name">{s['name']}</div>
 </div>
 <div class="cut"></div>
 <div class="code">{bars()}<div class="num">{s['num']}</div></div>
 <div class="meta"><div><span>유효기간</span>{s['exp']} 까지 {dd}</div><div><span>사용처</span>{s['where']}</div><div><span>주문번호</span>{s['order']}</div></div>
</div>
<div class="btnA">매장에서 바코드 보여주기</div>
<div class="foot">시연용 샘플 이미지 · 실제로 사용할 수 없어요</div>'''
        bg = '#f2f3f5'
    else:
        body = f'''{status(s['time'], s['c'], '#fff')}
<div class="headB" style="background:{s['c']}"><div class="bb">{s['brand']}</div><div class="bk">모바일 {s['kind']}</div></div>
<div class="cardB">
 <div class="heroB" style="background:{s['bg']}">{art(s)}</div>
 <div class="name c">{s['name']}</div>
 <div class="code">{bars()}<div class="num">{s['num']}</div></div>
 <table class="tb">
  <tr><th>상품명</th><td>{s['name']}</td></tr>
  <tr><th>교환처</th><td>{s['where']}</td></tr>
  <tr><th>유효기간</th><td>~ {s['exp']} {dd}</td></tr>
  <tr><th>주문번호</th><td>{s['order']}</td></tr>
 </table>
 <div class="sample">SAMPLE · 시연용 견본이에요 · 실제로 쓸 수 없어요</div>
</div>'''
        bg = '#ffffff'
    return f'<div class="phone" id="gifticon-{i+1:02d}" style="background:{bg}">{body}<div class="nav"></div></div>'


css = '''
* { box-sizing: border-box; margin: 0; padding: 0; }
body { font-family: "Noto Sans KR", sans-serif; color: #111; background: #ddd; display: flex; flex-wrap: wrap; gap: 40px; padding: 40px; letter-spacing: -0.2px; }
svg { display: block; }
.phone { width: 412px; height: 915px; position: relative; overflow: hidden; flex: none; }
.status { height: 34px; display: flex; align-items: center; justify-content: space-between; padding: 0 20px; font-size: 14px; font-weight: 600; }
.status .r { display: flex; gap: 6px; align-items: center; }
.bat { width: 18px; height: 10px; border: 1.5px solid #111; border-radius: 3px; display: inline-block; }
.nav { position: absolute; bottom: 8px; left: 156px; width: 100px; height: 4px; border-radius: 2px; background: #111; }
.top { height: 52px; display: flex; align-items: center; padding: 0 16px; gap: 12px; font-size: 18px; font-weight: 700; background: #fff; border-bottom: 1px solid #eee; }
.cardA { margin: 16px 18px 0; background: #fff; border-radius: 18px; overflow: hidden; box-shadow: 0 2px 10px rgba(0,0,0,.06); }
.hero { height: 240px; position: relative; display: flex; align-items: center; justify-content: center; }
.chip { position: absolute; left: 16px; top: 16px; background: #fff; border-radius: 14px; padding: 4px 12px; font-size: 13px; font-weight: 700; }
.pad { padding: 14px 20px 4px; }
.msgrow { display: flex; gap: 10px; align-items: center; margin-bottom: 12px; }
.av { width: 32px; height: 32px; border-radius: 16px; background: #fdd835; display: flex; align-items: center; justify-content: center; font-weight: 700; font-size: 14px; }
.bub { background: #f2f3f5; border-radius: 14px; padding: 7px 14px; font-size: 14px; }
.brand { font-size: 14px; color: #777; }
.name { font-size: 24px; font-weight: 700; margin-top: 2px; }
.name.c { text-align: center; margin: 6px 20px 0; font-size: 21px; }
.cut { border-top: 1.5px dashed #ddd; margin: 12px 20px 0; }
.code { padding: 14px 0 4px; display: flex; flex-direction: column; align-items: center; }
.num { font-size: 18px; letter-spacing: 4px; margin-top: 8px; font-weight: 600; }
.meta { padding: 8px 22px 16px; font-size: 14px; line-height: 2; }
.meta span { display: inline-block; width: 70px; color: #999; }
.meta span.dd { width: auto; color: #fff; }
.dd { display: inline-block; background: #222; color: #fff; border-radius: 6px; padding: 0 7px; font-size: 12px; font-weight: 700; line-height: 20px; margin-left: 4px; }
.dd.u { background: #e5484d; }
.btnA { margin: 14px 18px 0; height: 52px; border-radius: 12px; background: #1c1c1e; color: #fff; display: flex; align-items: center; justify-content: center; font-size: 16px; font-weight: 700; }
.foot { text-align: center; font-size: 12px; color: #999; margin-top: 12px; }
.headB { height: 96px; color: #fff; padding: 16px 24px; }
.bb { font-size: 26px; font-weight: 800; }
.bk { font-size: 14px; opacity: .85; margin-top: 2px; }
.cardB { margin: -14px 16px 0; background: #fff; border-radius: 16px; box-shadow: 0 4px 16px rgba(0,0,0,.08); padding-bottom: 16px; }
.heroB { margin: 16px 16px 0; border-radius: 12px; height: 210px; display: flex; align-items: center; justify-content: center; }
.tb { width: 348px; margin: 12px 20px 0; border-collapse: collapse; font-size: 14px; }
.tb th { width: 74px; text-align: left; color: #888; font-weight: 400; padding: 9px 0; border-top: 1px solid #eee; vertical-align: top; }
.tb td { padding: 9px 0; border-top: 1px solid #eee; }
.sample { margin: 14px 20px 0; text-align: center; font-size: 12px; color: #999; background: #f6f6f6; border-radius: 8px; padding: 8px; }
'''
html = ('<!doctype html><html><head><meta charset="utf-8"><title>SnapSpot gifticon samples</title><style>' + css +
        '</style></head><body>' + ''.join(phone(i, s) for i, s in enumerate(S)) + '</body></html>')
open(out, 'w', encoding='utf-8').write(html)
print(len(html))
