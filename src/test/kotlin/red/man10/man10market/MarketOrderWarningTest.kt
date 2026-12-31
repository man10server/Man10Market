package red.man10.man10market

import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

class MarketOrderWarningTest {

    private val settings = MarketOrderSettings()

    private fun warn(amount: Int, dailyVolume: Double?, vararg levels: Pair<Int, Int>): MarketOrderWarning {
        val book = levels.map { (price, lot) -> OrderBookLevelResponse(price.toDouble(), lot.toLong(), 1) }
        return MarketOrderWarning.of(MarketQuote.of(amount, book)!!, dailyVolume, settings)
    }

    @Test
    @DisplayName("注意: 普段どおりの注文では、何も目立たせない")
    fun usualOrder() {
        assertEquals(MarketOrderWarning(amount = false, priceGap = false, totalPrice = false), warn(16, 343.0, 7049 to 10, 7100 to 50))
    }

    @Test
    @DisplayName("注意: 個数は、65個以上で、普段の1日の出来高の 1/4 以上の時だけ目立たせる。出来高が分からなければ目立たせない")
    fun amount() {
        assertEquals(false, warn(85, 343.0, 10 to 1000).amount)     // 1/4 は 85.75 個
        assertEquals(true, warn(86, 343.0, 10 to 1000).amount)
        assertEquals(false, warn(64, 0.0, 10 to 1000).amount)
        assertEquals(true, warn(65, 0.0, 10 to 1000).amount)
        assertEquals(false, warn(1000, null, 10 to 1000).amount)
    }

    @Test
    @DisplayName("注意: 金額は、30万円以上なら目立たせる")
    fun totalPrice() {
        assertEquals(false, warn(1, 343.0, 299_999 to 1).totalPrice)
        assertEquals(MarketOrderWarning(amount = false, priceGap = false, totalPrice = true), warn(1, 343.0, 300_000 to 1))
    }

    @Test
    @DisplayName("注意: 平均の単価が一番良い値段から 20% 以上離れていれば、金額を目立たせる。合計が1万円に届かない注文は除く")
    fun priceGap() {
        assertEquals(MarketOrderWarning(amount = false, priceGap = true, totalPrice = true), warn(2, 343.0, 10_000 to 1, 14_000 to 1))
        assertEquals(false, warn(2, 343.0, 10_000 to 1, 13_900 to 1).totalPrice)
        assertEquals(true, warn(2, 343.0, 14_000 to 1, 8_000 to 1).priceGap)    // 売り: 平均 11,000 円で、21% 安い
        assertEquals(false, warn(2, 343.0, 2 to 1, 9_000 to 1).totalPrice)
    }

    @Test
    @DisplayName("設定: 同梱の config.yml の値は、設定が無い時の既定値と同じ")
    fun bundledConfigMatchesDefaults() {

        val config = YamlConfiguration.loadConfiguration(File("src/main/resources/config.yml"))

        assertEquals(true, config.isConfigurationSection("marketOrder.warning"))
        assertEquals(settings, MarketOrderSettings.from(config))
        assertEquals(settings, MarketOrderSettings.from(YamlConfiguration()))
    }

    @Test
    @DisplayName("設定: 書いた値が使われ、書いていない項目は既定値になる")
    fun customConfig() {

        val config = YamlConfiguration()
        config.set("marketOrder.tolerancePercent", 10)
        config.set("marketOrder.warning.totalPrice", 1_000_000)

        assertEquals(
            settings.copy(tolerancePercent = 10, warnTotalPrice = 1_000_000),
            MarketOrderSettings.from(config)
        )
    }
}
