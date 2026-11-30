package red.man10.man10market.menu

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import red.man10.man10itembank.ItemBankAPI
import red.man10.man10itembank.menu.MenuFramework
import red.man10.man10market.Man10Market
import red.man10.man10market.Market
import red.man10.man10market.Util

class BuyMenu(p: Player, private val item: String) : MenuFramework(p, 9, "§a§lクリックしてアイテムを買う") {

    private val tradeLot = arrayOf(1, 2, 4, 8, 16, 32, 64)

    override fun init() {

        val data = ItemBankAPI.getItemData(item)

        val infoButton = Button(Material.LIME_STAINED_GLASS_PANE)
        infoButton.setClickAction {}
        setButton(infoButton, 0)
        setButton(infoButton, 8)

        Market.getOrderList(item) { order ->

            val sells = order?.filter { o -> o.sell }

            if (sells.isNullOrEmpty()) {
                Util.msg(p, "§c§l現在のこのアイテムの注文がありません")
                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable { p.closeInventory() })
                return@getOrderList
            }

            //買える個数の上限(売りの指値の残りの合計)
            val available = sells.sumOf { o -> o.lot }

            tradeLot.forEach {

                val button = Button(data!!.item!!.type)
                if (data.item!!.hasItemMeta() && data.item!!.itemMeta.hasCustomModelData()) {
                    button.cmd(data.item!!.itemMeta.customModelData)
                }

                //売りの指値の残りより多い個数は、残りの分しか買えない。ボタンの金額も、その分だけになる
                if (it <= available) {
                    button.title("§e§l${it}個買う (予想必要金額${Util.format(getRequirePrice(it, sells))}円)")
                    button.lore(mutableListOf("§cシフト左クリックで買うことができます"))
                } else {
                    button.title("§e§l${it}個買う §c§l(売り注文は残り${available}個)")
                    button.lore(mutableListOf(
                        "§c${available}個だけ購入されます(予想必要金額${Util.format(getRequirePrice(it, sells))}円)",
                        "§cシフト左クリックで買うことができます"
                    ))
                }

                val icon = button.icon()
                icon.amount = it

                button.setClickAction { e ->
                    if (e.isLeftClick && e.isShiftClick){
                        Market.sendMarketBuy(p.uniqueId, item, it, true)
                    } else {
                        //押し間違いを防ぐためにシフトを求めているが、無反応だと壊れているように見える
                        Util.msg(p, "§e§lシフトを押しながら左クリックすると購入できます")
                    }
                }

                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable { menu.addItem(icon) })
            }
        }
    }

    private fun getRequirePrice(lot: Int, list: List<Market.OrderData>): Double {
        //残り個数
        var remainAmount = lot
        var requirePrice = 0.0

        for (order in list.sortedBy { it.price }) {

            if (remainAmount <= 0)
                return requirePrice

            val trade = if (order.lot > remainAmount) remainAmount else order.lot

            requirePrice += trade * order.price
            remainAmount -= trade

        }

        return requirePrice
    }

}