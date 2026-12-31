package red.man10.man10market

import org.bukkit.configuration.ConfigurationSection

/**
 * 成行注文の確認の設定(config.yml の marketOrder)。
 *
 * @param confirmSeconds 確定のボタンが有効な秒数
 * @param tolerancePercent 見せた金額から、何%までの不利な値動きなら、そのまま約定させるか
 * @param warnAmount 個数を目立たせる条件: この個数以上で、
 * @param warnDailyVolumePercent かつ、普段の1日の出来高の、この割合(%)以上
 * @param warnTotalPrice 金額を目立たせる条件: 合計がこの額(円)以上。または、
 * @param warnPriceGapPercent 平均の単価が、一番良い値段からこの割合(%)以上離れていて、
 * @param warnPriceGapMinTotal かつ、合計がこの額(円)以上
 */
data class MarketOrderSettings(
    val confirmSeconds: Int = 30,
    val tolerancePercent: Int = 5,
    val warnAmount: Int = 65,
    val warnDailyVolumePercent: Int = 25,
    val warnTotalPrice: Long = 300_000,
    val warnPriceGapPercent: Int = 20,
    val warnPriceGapMinTotal: Long = 10_000,
) {

    companion object {

        private val DEFAULT = MarketOrderSettings()

        /**
         * config.yml から読む。書かれていない項目は既定値になる(前の版から使っている config.yml には、この設定が無い)。
         * getConfigurationSection は、無い項目を空で作ってしまい、価格マップの登録を保存する時に書き出されるので使わない
         */
        fun from(config: ConfigurationSection): MarketOrderSettings = MarketOrderSettings(
            confirmSeconds = config.getInt("marketOrder.confirmSeconds", DEFAULT.confirmSeconds).coerceAtLeast(5),
            tolerancePercent = config.getInt("marketOrder.tolerancePercent", DEFAULT.tolerancePercent).coerceIn(0, 100),
            warnAmount = config.getInt("marketOrder.warning.amount", DEFAULT.warnAmount),
            warnDailyVolumePercent = config.getInt("marketOrder.warning.dailyVolumePercent", DEFAULT.warnDailyVolumePercent),
            warnTotalPrice = config.getLong("marketOrder.warning.totalPrice", DEFAULT.warnTotalPrice),
            warnPriceGapPercent = config.getInt("marketOrder.warning.priceGapPercent", DEFAULT.warnPriceGapPercent),
            warnPriceGapMinTotal = config.getLong("marketOrder.warning.priceGapMinTotal", DEFAULT.warnPriceGapMinTotal),
        )
    }
}

/**
 * 成行注文の確認で、目立たせるもの。
 *
 * @param amount 個数が多い
 * @param priceGap 板が薄く、一番良い値段から大きく離れた値段まで約定する
 * @param totalPrice 金額が多い([priceGap] の場合を含む)
 */
data class MarketOrderWarning(val amount: Boolean, val priceGap: Boolean, val totalPrice: Boolean) {

    val any: Boolean get() = amount || totalPrice

    companion object {

        /** @param dailyVolume 普段の1日の出来高。分からなければ null で、個数は目立たせない */
        fun of(quote: MarketQuote, dailyVolume: Double?, settings: MarketOrderSettings): MarketOrderWarning {

            val priceGap = quote.priceGapPercent >= settings.warnPriceGapPercent
                    && quote.totalPrice >= settings.warnPriceGapMinTotal

            return MarketOrderWarning(
                amount = dailyVolume != null
                        && quote.amount >= settings.warnAmount
                        && quote.amount * 100.0 >= dailyVolume * settings.warnDailyVolumePercent,
                priceGap = priceGap,
                totalPrice = priceGap || quote.totalPrice >= settings.warnTotalPrice,
            )
        }
    }
}
