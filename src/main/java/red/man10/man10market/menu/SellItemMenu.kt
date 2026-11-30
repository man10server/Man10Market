package red.man10.man10market.menu

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import red.man10.man10itembank.ItemBankAPI
import red.man10.man10itembank.menu.MenuFramework
import red.man10.man10market.Man10Market
import red.man10.man10market.Market
import red.man10.man10market.OrderBookLevelResponse
import red.man10.man10market.Util

/**
 * 1つの銘柄を、個数を選んで成行売りするメニュー。購入メニュー(BuyMenu)と対になる。
 *
 * 売るのはアイテムバンクに入っている分。手持ちのアイテムを売りたい場合のために、
 * まとめて売るメニュー(SellMenu)を開くボタンも置く。
 */
class SellItemMenu(p: Player, private val item: String) : MenuFramework(p, 9, "§c§lクリックしてアイテムを売る") {

    private val tradeLot = arrayOf(1, 2, 4, 8, 16, 32, 64)

    override fun init() {

        val data = ItemBankAPI.getItemData(item)

        val boxButton = Button(Material.CHEST)
        boxButton.title("§c§l手持ちのアイテムをまとめて売る")
        boxButton.lore(mutableListOf("§fインベントリのアイテムを入れて売るメニューを開きます"))
        boxButton.setClickAction { SellMenu(p).open() }
        setButton(boxButton, 8)

        Market.getOrderBook(item) { book ->

            //買いの指値は、高い順(約定していく順)に並んでいる
            val buys = book?.buy
            val template = data?.item

            if (buys.isNullOrEmpty() || template == null) {
                Util.msg(p, "§c§l現在このアイテムの買い注文がありません")
                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable { p.closeInventory() })
                return@getOrderBook
            }

            //売れる個数の上限(買いの指値の残りの合計)
            val available = buys.sumOf { o -> o.lot }

            ItemBankAPI.getItemAmount(p.uniqueId, item) { amount ->

                //取得できなかった場合(null や -1)は、在庫が分からないものとして扱う
                val stock = amount?.takeIf { it >= 0 }

                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable {

                    val infoButton = Button(Material.PAPER)
                    infoButton.title("§b§l$item")
                    infoButton.lore(mutableListOf(
                        "§aアイテムバンクの在庫:§e${stock?.let { "${it}個" } ?: "取得できません"}",
                        "§a買い注文の残り:§e${available}個",
                        "§a買値:§e${Util.format(buys.first().price)}円"
                    ))
                    infoButton.setClickAction {}
                    setButton(infoButton, 0)

                    tradeLot.forEachIndexed { index, lot ->

                        val button = Button(template.type)
                        if (template.hasItemMeta() && template.itemMeta.hasCustomModelData()) {
                            button.cmd(template.itemMeta.customModelData)
                        }

                        val shortOfStock = stock != null && lot > stock

                        when {
                            shortOfStock -> {
                                button.title("§7§l${lot}個売る §c§l(在庫は${stock}個)")
                                button.lore(mutableListOf(
                                    "§cアイテムバンクの在庫が足りません",
                                    "§f手持ちのアイテムは、右端のボタンから売れます"
                                ))
                            }

                            //買いの指値の残りより多い個数は、残りの分しか売れない
                            lot > available -> {
                                button.title("§e§l${lot}個売る §c§l(買い注文は残り${available}個)")
                                button.lore(mutableListOf(
                                    "§c${available}個だけ売却されます(予想受取金額${Util.format(getExpectedPrice(lot, buys))}円)",
                                    "§cシフト左クリックで売ることができます"
                                ))
                            }

                            else -> {
                                button.title("§e§l${lot}個売る (予想受取金額${Util.format(getExpectedPrice(lot, buys))}円)")
                                button.lore(mutableListOf("§cシフト左クリックで売ることができます"))
                            }
                        }

                        button.icon().amount = lot

                        button.setClickAction { e ->
                            when {
                                shortOfStock ->
                                    Util.msg(p, "§c§lアイテムバンクの在庫が足りません(在庫:${stock}個)")

                                e.isLeftClick && e.isShiftClick ->
                                    Market.sendMarketSell(p.uniqueId, item, lot)

                                //押し間違いを防ぐためにシフトを求めているが、無反応だと壊れているように見える
                                else -> Util.msg(p, "§e§lシフトを押しながら左クリックすると売却できます")
                            }
                        }

                        setButton(button, index + 1)
                    }
                })
            }
        }
    }

    //買いの指値に高い順に売っていった場合の合計額
    private fun getExpectedPrice(lot: Int, buys: List<OrderBookLevelResponse>): Double {
        //残り個数
        var remainAmount = lot.toLong()
        var expectedPrice = 0.0

        for (level in buys) {

            if (remainAmount <= 0)
                return expectedPrice

            val trade = if (level.lot > remainAmount) remainAmount else level.lot

            expectedPrice += trade * level.price
            remainAmount -= trade

        }

        return expectedPrice
    }

}
