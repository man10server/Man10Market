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

class BuyMenu(p: Player, private val item: String) : MenuFramework(p, 9, "§a§lクリックしてアイテムを買う") {

    private val tradeLot = arrayOf(1, 2, 4, 8, 16, 32, 64)

    override fun init() {

        val data = ItemBankAPI.getItemData(item)

        val infoButton = Button(Material.LIME_STAINED_GLASS_PANE)
        infoButton.setClickAction {}
        setButton(infoButton, 0)
        setButton(infoButton, 8)

        Market.getOrderBook(item) { book ->

            val sells = book?.sell
            val template = data?.item

            if (sells.isNullOrEmpty() || template == null) {
                Util.msg(p, "§c§l現在のこのアイテムの注文がありません")
                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable { p.closeInventory() })
                return@getOrderBook
            }

            tradeLot.forEach {

                val button = Button(template.type)
                if (template.hasItemMeta() && template.itemMeta.hasCustomModelData()) {
                    button.cmd(template.itemMeta.customModelData)
                }

                button.title("§e§l${it}個買う (予想必要金額${Util.format(getRequirePrice(it, sells))}円)")
                button.lore(mutableListOf("§cシフト左クリックで買うことができます"))

                val icon = button.icon()
                icon.amount = it

                button.setClickAction { e ->
                    if (e.isLeftClick && e.isShiftClick){
                        Market.sendMarketBuy(p.uniqueId, item, it, true)
                    }
                }

                Bukkit.getScheduler().runTask(Man10Market.instance, Runnable { menu.addItem(icon) })
            }
        }
    }

    //売りの指値を安い順に買っていった場合の合計額
    private fun getRequirePrice(lot: Int, sells: List<OrderBookLevelResponse>): Double {
        //残り個数
        var remainAmount = lot.toLong()
        var requirePrice = 0.0

        for (level in sells) {

            if (remainAmount <= 0)
                return requirePrice

            val trade = if (level.lot > remainAmount) remainAmount else level.lot

            requirePrice += trade * level.price
            remainAmount -= trade

        }

        return requirePrice
    }

}
