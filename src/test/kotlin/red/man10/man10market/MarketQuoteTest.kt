package red.man10.man10market

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate

class MarketQuoteTest {

    private fun levels(vararg levels: Pair<Int, Int>) =
        levels.map { (price, lot) -> OrderBookLevelResponse(price.toDouble(), lot.toLong(), 1) }

    @Test
    @DisplayName("見積もり: 板の良い値段から順に、注文した個数に達するまで約定する")
    fun fillsFromBestPrice() {

        val quote = MarketQuote.of(16, levels(7049 to 10, 7100 to 50, 8000 to 60))!!

        assertEquals(listOf(MarketQuote.Fill(7049.0, 10), MarketQuote.Fill(7100.0, 6)), quote.fills)
        assertEquals(16, quote.amount)
        assertEquals(113_090.0, quote.totalPrice)
        assertEquals(7068.125, quote.averagePrice)
        assertEquals(7049.0, quote.bestPrice)
        assertEquals(7100.0, quote.worstPrice)
    }

    @Test
    @DisplayName("見積もり: 板の注文が足りなければ、ある分だけになる。1つも無ければ null")
    fun shortBook() {

        val quote = MarketQuote.of(16, levels(7049 to 10, 7100 to 2))!!

        assertEquals(16, quote.requested)
        assertEquals(12, quote.amount)
        assertEquals(84_690.0, quote.totalPrice)
        assertNull(MarketQuote.of(16, emptyList()))
    }

    @Test
    @DisplayName("見積もり: 上限は切り捨て、下限は切り上げで、許す割合を超えない。割合が 0 なら、見積もりと同じ")
    fun totalPriceLimits() {

        val quote = MarketQuote.of(16, levels(7049 to 10, 7100 to 6))!!

        assertEquals(118_744, quote.maxTotalPrice(5))   // 118,744.5
        assertEquals(107_436, quote.minTotalPrice(5))   // 107,435.5
        assertEquals(113_090, quote.maxTotalPrice(0))
        assertEquals(113_090, quote.minTotalPrice(0))
    }

    @Test
    @DisplayName("見積もり: 1円の注文でも、下限は 1 円より小さくならない(サービスは 1 以上しか受け付けない)")
    fun minTotalPriceIsAtLeastOne() {
        assertEquals(1, MarketQuote.of(1, levels(1 to 1))!!.minTotalPrice(5))
        assertEquals(1, MarketQuote.of(1, levels(1 to 1))!!.minTotalPrice(100))
    }

    @Test
    @DisplayName("見積もり: 平均の単価と一番良い値段の差は、買い(高くなる)でも売り(安くなる)でも、正の割合になる")
    fun priceGap() {
        assertEquals(50.0, MarketQuote.of(2, levels(100 to 1, 200 to 1))!!.priceGapPercent, 0.001)
        assertEquals(25.0, MarketQuote.of(2, levels(200 to 1, 100 to 1))!!.priceGapPercent, 0.001)
    }

    @Test
    @DisplayName("普段の出来高: 昨日までの7日分を7で割る。今日の途中の足と、8日前より古い足は含めず、足の無い日は 0 個と数える")
    fun averageDailyVolume() {

        val candles = listOf(
            CandleResponse("2026-12-23T00:00:00", 1_000_000),
            CandleResponse("2026-12-24T00:00:00", 300),
            CandleResponse("2026-12-28T00:00:00", 330),
            CandleResponse("2026-12-30T00:00:00", 70),
            CandleResponse("2026-12-31T00:00:00", 1_000_000),
        )

        assertEquals(100.0, DailyVolume.average(candles, LocalDate.of(2026, 12, 31)))
        assertEquals(0.0, DailyVolume.average(emptyList(), LocalDate.of(2026, 12, 31)))
    }
}
