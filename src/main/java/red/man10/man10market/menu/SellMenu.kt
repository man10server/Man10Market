package red.man10.man10market.menu

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import red.man10.man10itembank.ItemBankAPI
import red.man10.man10itembank.ItemData
import red.man10.man10itembank.menu.MenuFramework
import red.man10.man10market.Man10Market.Companion.instance
import red.man10.man10market.Market
import red.man10.man10market.Util.msg

class SellMenu(p: Player) : MenuFramework(p, 54, "§c§lアイテムを売る") {

    override fun init() {
        val putButton = Button(Material.RED_STAINED_GLASS_PANE)
        putButton.title("§c§lクリックしてすべて売る")
        putButton.lore(mutableListOf(
            "§c売却に失敗したアイテムは/mibに保存されます",
            "§e売らずに閉じた場合、アイテムは手元に戻ります"
        ))

        putButton.setClickAction { e ->
            sellItems(p, e.inventory)
        }

        arrayOf(45, 46, 47, 48, 49, 50, 51, 52, 53).forEach { setButton(putButton, it) }

        //閉じただけでは売らない。成行売りは取り消せないので、売るのはボタンを押した時だけにする
        setCloseAction { e ->
            returnItems(e.inventory)
        }
    }

    /** メニューに残っているアイテムを、売らずに現物のまま返す */
    private fun returnItems(menu: Inventory) {

        val remaining = mutableListOf<ItemStack>()

        for (i in 0 until 45) {

            val item = menu.getItem(i) ?: continue

            //ボタンが紛れ込んだ場合。プレイヤーに渡すとメニューの外でボタンが増える
            if (!Button.isButton(item) && !item.type.isAir && item.amount > 0) {
                remaining.add(item.clone())
            }

            menu.setItem(i, null)
        }

        if (remaining.isEmpty()) return

        msg(p, "§e売却せずに閉じたため、アイテムを返却しました")
        giveBack(remaining, "売却メニューを閉じた")
    }

    private fun sellItems(p: Player, menu: Inventory) {

        val sellData = HashMap<String, Int>()
        val untradable = mutableListOf<ItemStack>()

        for (i in 0 until 45) {

            val item = menu.getItem(i) ?: continue

            //ボタンが紛れ込んだ場合。プレイヤーに渡すとメニューの外でボタンが増える
            if (Button.isButton(item)) {
                menu.setItem(i, null)
                continue
            }

            val data = ItemData.getItemData(item)

            //取扱いのないアイテムはメニューを閉じると消えるため、現物のまま返す
            if (data == null) {
                untradable.add(item.clone())
                menu.setItem(i, null)
                continue
            }

            val amount = sellData[data.itemKey] ?: 0
            sellData[data.itemKey] = amount + item.amount
            item.amount = 0
        }

        if (untradable.isNotEmpty()) {
            msg(p, "§c§l取扱いのないアイテムは売却できないため返却しました")
            giveBack(untradable, "取扱い外")
        }

        sellData.forEach { (key, amount) ->

            ItemBankAPI.addItemAmount(p.uniqueId, p.uniqueId, key, amount) { result ->

                //現物はすでにメニューから消しているため、倉庫へ入らなかった分は必ず返す
                if (result == null) {
                    msg(p, "§c§l${key}をアイテムバンクに預けられなかったため返却しました")
                    giveBack(key, amount)
                    return@addItemAmount
                }

                Market.sendMarketSell(p.uniqueId, key, amount)
            }
        }

    }

    /**
     * 倉庫へ書き込めなかったアイテムを現物で返す。
     *
     * 旧実装は書き込みの成否を見ずにメニューからアイテムを消し、失敗しても
     * そのまま sendMarketSell を呼んでいたため、DB障害時はアイテムが消えていた。
     */
    private fun giveBack(key: String, amount: Int) {

        val template = ItemBankAPI.getItemData(key)?.item

        if (template == null) {
            instance.logger.severe(
                "返却するアイテムを特定できませんでした player=${p.name} uuid=${p.uniqueId} " +
                        "item_key=$key amount=$amount"
            )
            return
        }

        val stacks = mutableListOf<ItemStack>()
        var rest = amount
        val max = template.maxStackSize.coerceAtLeast(1)

        while (rest > 0) {
            val stack = template.clone()
            stack.amount = minOf(rest, max)
            rest -= stack.amount
            stacks.add(stack)
        }

        giveBack(stacks, "item_key=$key")
    }

    /** 現物をプレイヤーへ返す。メインスレッドで実行する */
    private fun giveBack(stacks: List<ItemStack>, context: String) {

        Bukkit.getScheduler().runTask(instance, Runnable {

            if (!p.isOnline) {
                //返却先が居ないので、手動で復旧できるようログに残す
                stacks.forEach {
                    instance.logger.severe(
                        "返却できませんでした player=${p.name} uuid=${p.uniqueId} " +
                                "$context item=${it.type} amount=${it.amount}"
                    )
                }
                return@Runnable
            }

            //入り切らない分は足元に落とす
            p.inventory.addItem(*stacks.toTypedArray()).values.forEach { leftover ->
                p.world.dropItem(p.location, leftover)
            }
        })
    }

}
