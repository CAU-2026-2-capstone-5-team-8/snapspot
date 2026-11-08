package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TasteKindsTest {
    private val hansik = "음식점 > 한식"

    private fun save(path: String) = TasteSave(
        Place(id = path, name = path, address = "", category = "식당", note = "", endDate = null, latitude = 0.0, longitude = 0.0, radius = 200, imageUri = null, createdAt = 0),
        path,
    )

    private fun doc(name: String, path: String) = KakaoDoc(id = name, place_name = name, category_name = path, x = "0", y = "0")

    @Test
    fun `the table ships with the app and knows the common kinds`() {
        assertTrue(KindTable.kinds.containsAll(listOf("곰탕", "국밥", "설렁탕", "냉면", "미술관", "공연장,연극극장")), KindTable.kinds.size.toString())
        assertTrue(KindTable.cosine(hansik, "국밥", "곰탕") != null)
        assertEquals(KindTable.cosine(hansik, "곰탕", "국밥"), KindTable.cosine(hansik, "국밥", "곰탕"))
    }

    @Test
    fun `soups come close to a saved 곰탕 place, barbecue does not`() {
        val gukbap = kindCredit(hansik, "곰탕", "국밥")
        val seolleongtang = kindCredit(hansik, "곰탕", "설렁탕")
        val meat = kindCredit(hansik, "곰탕", "육류,고기")
        assertTrue(seolleongtang >= gukbap && gukbap > 0.5 && meat < 0.1, "설렁탕 $seolleongtang, 국밥 $gukbap, 고기 $meat")
        assertTrue(categorySimilarity("$hansik > 곰탕", "$hansik > 국밥") > categorySimilarity("$hansik > 곰탕", "$hansik > 육류,고기"))
        assertEquals(1.0, kindCredit(hansik, "곰탕", "곰탕"))
        assertEquals(0.0, kindCredit(hansik, "곰탕", "없는종류"))
    }

    @Test
    fun `a 국밥 place is a match for a 곰탕 lover, barbecue is a loose one`() {
        val saves = listOf(save("$hansik > 곰탕"))
        assertTrue(!looseMeal(doc("국밥집", "$hansik > 국밥"), saves))
        assertTrue(looseMeal(doc("고깃집", "$hansik > 육류,고기"), saves))
    }

    @Test
    fun `a place named after its generic kind is not a franchise`() {
        assertTrue(!isFranchise("냉면왕", "$hansik > 냉면"))
        assertTrue(!isFranchise("곰탕이야기", "$hansik > 곰탕"))
        assertTrue(isFranchise("스타벅스 성수점", "음식점 > 카페 > 커피전문점 > 스타벅스"))
    }
}
