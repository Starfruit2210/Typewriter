package com.typewritermc.utils

import com.typewritermc.engine.paper.utils.tickRateToMs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TickMsTest : FunSpec({
    test("tick rate converts to milliseconds per tick") {
        tickRateToMs(20f) shouldBe 50L
        tickRateToMs(10f) shouldBe 100L
    }

    test("invalid tick rates fall back to 50ms and never reach zero") {
        tickRateToMs(0f) shouldBe 50L
        tickRateToMs(-5f) shouldBe 50L
        tickRateToMs(Float.NaN) shouldBe 50L
        tickRateToMs(10_000f) shouldBe 1L
    }
})
