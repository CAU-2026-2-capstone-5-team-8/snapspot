package com.capstone.snapspot.core

/**
 * Kakao category paths, as its Local search gave them on 2026-11-26 around 23 spots in Korea. Under 음식점
 * every kind found is here; "순대,순댓국" and "전통주점" come from docs/ and older tests.
 */
private fun under(parent: String, kinds: String) = kinds.trim().split(Regex("\\s+")).map { "$parent > $it" }

val KAKAO_MEALS: List<String> =
    under("음식점", "한식 일식 중식 양식 분식 아시아음식 뷔페 치킨 도시락 샐러드 샤브샤브 패스트푸드 패밀리레스토랑 푸드코트 철판요리 퓨전요리 구내식당 기사식당 야식") +
        under("음식점 > 한식", "감자탕 곰탕 국밥 국수 냉면 두부전문점 사철탕,영양탕 설렁탕 수제비 순대 쌈밥 육류,고기 주먹밥 죽 찌개,전골 한정식 해물,생선 해장국") +
        under("음식점 > 한식 > 국수", "칼국수") +
        under("음식점 > 한식 > 육류,고기", "갈비 곱창,막창 닭요리 불고기,두루치기 삼겹살 오리 족발,보쌈") +
        under("음식점 > 한식 > 육류,고기 > 닭요리", "삼계탕") +
        under("음식점 > 한식 > 해물,생선", "게,대게 굴,전복 매운탕,해물탕 복어 아구 장어 조개 추어 회") +
        under("음식점 > 일식", "돈까스,우동 일본식라면 일식집 참치회 초밥,롤") +
        under("음식점 > 중식", "양꼬치 중국요리") +
        under("음식점 > 양식", "멕시칸,브라질 스테이크,립 스페인음식 이탈리안 프랑스음식 피자 해산물 햄버거") +
        under("음식점 > 양식 > 해산물", "바닷가재") +
        under("음식점 > 분식", "떡볶이") +
        under("음식점 > 아시아음식", "동남아음식 인도음식 튀르키예음식") +
        under("음식점 > 아시아음식 > 동남아음식", "베트남음식 태국음식") +
        under("음식점 > 뷔페", "고기뷔페 채식뷔페 한식뷔페 해산물뷔페") +
        under("음식점 > 도시락", "배달도시락") +
        under("음식점 > 패스트푸드", "샌드위치") +
        under("음식점 > 퓨전요리", "퓨전일식 퓨전중식 퓨전한식") +
        under("음식점 > 한식", "순대,순댓국")

val KAKAO_BARS: List<String> =
    under("음식점", "술집") + under("음식점 > 술집", "실내포장마차 오뎅바 와인바 일본식주점 칵테일바 호프,요리주점 전통주점")

val KAKAO_CAFES: List<String> =
    under("음식점", "카페") +
        under("음식점 > 카페", "다방 생과일전문점 전통찻집 커피전문점 테마카페") +
        under("음식점 > 카페 > 테마카페", "갤러리카페 고양이카페 디저트카페 떡카페 라이브카페 무인카페 북카페 사주카페 애견카페") +
        under("음식점 > 간식", "도넛 아이스크림 제과,베이커리")

/** Snacks to take along: neither a café nor a meal. */
val KAKAO_SNACKS: List<String> = under("음식점", "간식") + under("음식점 > 간식", "닭강정 떡,한과 초콜릿 토스트")

/** Not restaurants, with a dish or a short kind in the name (죽, 회, 게, 해물, 두부, 식품, 요리). */
val KAKAO_NOT_FOOD: List<String> = listOf(
    "문화,예술 > 미술,공예 > 가죽공예",
    "가정,생활 > 패션 > 의류판매 > 가죽,모피",
    "문화,예술 > 종교 > 기독교 > 교회",
    "사회,공공기관 > 단체,협회",
    "여행 > 숙박 > 게스트하우스",
    "여행 > 관광,명소 > 해수욕장,해변",
    "가정,생활 > 식품판매",
    "가정,생활 > 식품판매 > 두부",
    "가정,생활 > 식품판매 > 밀키트",
    "가정,생활 > 식품판매 > 반찬가게",
    "가정,생활 > 식품판매 > 수산물판매",
    "가정,생활 > 식품판매 > 정육점",
    "가정,생활 > 목욕탕,사우나",
    "교육,학문 > 학원 > 요리학원",
    "교통,수송 > 휴게소",
    "서비스,산업 > 식품 > 식품가공,제조 > 면류가공",
    "서비스,산업 > 식품 > 식품서비스업 > 출장요리",
)

/** A chain's path ends in its brand → the category to save. Real paths, most with several branches. */
val KAKAO_BRANDS: Map<String, String> = mapOf(
    // Nothing in these brands says restaurant.
    "음식점 > 패스트푸드 > 맥도날드" to "패스트푸드",
    "음식점 > 패스트푸드 > 롯데리아" to "패스트푸드",
    "음식점 > 패스트푸드 > 샌드위치 > 써브웨이" to "샌드위치",
    "음식점 > 치킨 > BBQ" to "치킨",
    "음식점 > 한식 > 죽 > 본죽" to "죽",
    "음식점 > 한식 > 육류,고기 > 삼겹살 > 하남돼지집" to "삼겹살",
    "음식점 > 중식 > 중국요리 > 홍콩반점0410" to "중국요리",
    "음식점 > 패밀리레스토랑 > 애슐리" to "패밀리레스토랑",
    "음식점 > 분식 > 바르다김선생" to "분식",
    "음식점 > 샤브샤브 > 채선당 > 샤브보트" to "샤브보트",
    // These say café (다방, 빵), Kakao says meal.
    "음식점 > 분식 > 떡볶이 > 청년다방" to "떡볶이",
    "음식점 > 양식 > 피자 > 자가제빵선명희피자" to "피자",
    // These name the dish, and stay.
    "음식점 > 도시락 > 한솥도시락" to "한솥도시락",
    "음식점 > 한식 > 육류,고기 > 갈비 > 명륜진사갈비" to "명륜진사갈비",
    "음식점 > 치킨 > 교촌치킨" to "교촌치킨",
    // Cafés, bars and snacks.
    "음식점 > 카페 > 커피전문점 > 스타벅스" to "커피전문점",
    "음식점 > 간식 > 제과,베이커리 > 파리바게뜨" to "제과,베이커리",
    "음식점 > 술집 > 호프,요리주점 > 구도로통닭" to "호프,요리주점",
    "음식점 > 술집 > 호프,요리주점 > 생활맥주" to "호프,요리주점",
    "음식점 > 술집 > 실내포장마차 > 닭동가리" to "실내포장마차",
    "음식점 > 간식 > 토스트 > 이삭토스트" to "이삭토스트",
)
