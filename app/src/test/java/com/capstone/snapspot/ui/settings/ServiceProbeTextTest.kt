package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.StepProbe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What the debug screen says after its one-minute service test: when the check really ran, and what it counted. */
class ServiceProbeTextTest {
    @Test
    fun `a check that ran on time says how many steps it counted`() {
        assertEquals("60초 뒤에 확인했고, 그동안 104걸음을 셌어요.", serviceProbeText(StepProbe("counted", 104, 60_400, 61_000)))
    }

    @Test
    fun `a check that ran late says by how much`() {
        assertEquals("185초 뒤에 확인했고, 그동안 12걸음을 셌어요. 예정보다 125초 늦었어요.", serviceProbeText(StepProbe("counted", 12, 185_000, 186_000)))
    }

    @Test
    fun `a phone without the sensor still says when the check ran`() {
        assertEquals("걸음 센서를 읽을 수 없어요. 확인은 60초 뒤에 했어요.", serviceProbeText(StepProbe("unreadable", windowMs = 60_100)))
        assertEquals("걸음 센서를 읽을 수 없어요.", serviceProbeText(StepProbe("unreadable")))
    }

    @Test
    fun `running, refused and an interrupted count each have their own line`() {
        assertEquals("재는 중이에요. 1분 동안 걸어 보세요. 화면을 꺼도 돼요.", serviceProbeText(StepProbe("running")))
        assertEquals("서비스를 시작하지 못했어요.", serviceProbeText(StepProbe("refused")))
        assertEquals("61초 뒤에 확인했지만, 재는 동안 센서가 꺼졌어요.", serviceProbeText(StepProbe("interrupted", windowMs = 61_000)))
    }
}
