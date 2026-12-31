package red.man10.man10market

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 成行注文を、今の板に出した場合の見積もり。
 *
 * @param requested プレイヤーが注文しようとしている個数
 * @param fills 約定していく値段と個数。約定していく順(買いは安い順、売りは高い順)に並んでいる。空にはならない
 */
class MarketQuote private constructor(val requested: Int, val fills: List<Fill>) {

    data class Fill(val price: Double, val amount: Long)

    /** 約定する個数。板の注文が足りなければ、[requested] より少ない */
    val amount: Int = fills.sumOf { it.amount }.toInt()

    val totalPrice: Double = fills.sumOf { it.price * it.amount }

    val averagePrice: Double = totalPrice / amount

    /** 最初に約定する、一番良い値段 */
    val bestPrice: Double = fills.first().price

    /** 最後に約定する、一番悪い値段 */
    val worstPrice: Double = fills.last().price

    /** 平均の単価が、一番良い値段から何%離れているか(買いは高い方へ、売りは安い方へ) */
    val priceGapPercent: Double = (bestPrice * amount).let { best -> Math.abs(totalPrice - best) * 100 / best }

    /** 見積もりから tolerancePercent% の値上がりまでを許す場合の、合計額の上限 */
    fun maxTotalPrice(tolerancePercent: Int): Long =
        totalPrice.toLong() * (100 + tolerancePercent) / 100

    /** 見積もりから tolerancePercent% の値下がりまでを許す場合の、合計額の下限(端数は切り上げる) */
    fun minTotalPrice(tolerancePercent: Int): Long =
        ((totalPrice.toLong() * (100 - tolerancePercent) + 99) / 100).coerceAtLeast(1)

    companion object {

        /**
         * @param levels 相手になる指値。約定していく順に並んでいること
         * @return 相手になる指値が1つも無ければ null
         */
        fun of(requested: Int, levels: List<OrderBookLevelResponse>): MarketQuote? {

            var rest = requested.toLong()
            val fills = mutableListOf<Fill>()

            for (level in levels) {

                if (rest <= 0) break

                val trade = minOf(rest, level.lot)

                fills.add(Fill(level.price, trade))
                rest -= trade
            }

            return if (fills.isEmpty()) null else MarketQuote(requested, fills)
        }
    }
}

/** 普段の出来高 */
object DailyVolume {

    const val DAYS = 7

    /**
     * 昨日までの [DAYS] 日間に約定した個数の、1日あたりの平均。取引の無かった日は 0 個と数える。
     *
     * @param candles 日足
     * @param today 今日の日付。今日の足は、まだ途中なので含めない
     */
    fun average(candles: List<CandleResponse>, today: LocalDate): Double {

        val from = today.minusDays(DAYS.toLong())

        return candles
            .filter { LocalDateTime.parse(it.time).toLocalDate().let { date -> date >= from && date < today } }
            .sumOf { it.volume }
            .toDouble() / DAYS
    }
}
