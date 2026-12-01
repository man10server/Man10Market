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
import red.man10.man10market.OrderBookResponse
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 手持ちのアイテムを入れて、まとめて成行売りするメニュー。
 *
 * 成行売りは取り消せないので、2回のクリックで売る。1回目で、銘柄ごとに何個がいくらで売れるかの見込みを表示し、
 * 2回目で売却する。見込みを表示した後に中身が変わったら、1回目からやり直す。
 */
class SellMenu(p: Player) : MenuFramework(p, 54, "§c§lアイテムを売る") {

    private val buttonSlots = 45..53

    private val previewButton = Button(Material.RED_STAINED_GLASS_PANE)
    private val loadingButton = Button(Material.YELLOW_STAINED_GLASS_PANE)
    private val confirmButton = Button(Material.LIME_STAINED_GLASS_PANE)
    private val noBuyerButton = Button(Material.ORANGE_STAINED_GLASS_PANE)

    //見込みを表示した時の中身(銘柄 → 個数)。この中身のままであれば、次のクリックで売却する
    private var previewed: Map<String, Int>? = null

    //見込みを取得している間に中身が変わったり、メニューが閉じられたりした場合に、古い結果を捨てるための番号
    private var previewSerial = 0

    /** 銘柄1つの売却の見込み。板を取得できなかった場合は [known] がfalse */
    private class Estimate(val known: Boolean, val sold: Int, val proceeds: Double)

    override fun init() {

        previewButton.title("§c§lクリックして売却の見込みを見る")
        previewButton.lore(mutableListOf(
            "§fいくらで売れるかを表示します(まだ売却されません)",
            "§e売らずに閉じた場合、アイテムは手元に戻ります"
        ))
        previewButton.setClickAction { onButtonClick() }

        loadingButton.title("§e§l見込みを取得しています…")
        loadingButton.setClickAction {}

        confirmButton.setClickAction { onButtonClick() }
        noBuyerButton.setClickAction { onButtonClick() }

        showButton(previewButton)

        //中身を変えたら、見込みを出す所からやり直す
        setClickAction { e ->
            val clicked = e.currentItem
            if (clicked != null && Button.isButton(clicked)) return@setClickAction
            resetPreview()
        }

        //閉じただけでは売らない。成行売りは取り消せないので、売るのはボタンを押した時だけにする
        setCloseAction { e ->
            previewSerial++
            returnItems(e.inventory)
        }
    }

    private fun showButton(button: Button) {
        buttonSlots.forEach { setButton(button, it) }
    }

    private fun resetPreview() {

        if (previewed == null) return

        previewed = null
        previewSerial++
        showButton(previewButton)
    }

    /** 1回目のクリックでは見込みを表示し、中身がその時のままの2回目のクリックで売却する */
    private fun onButtonClick() {

        val contents = countTradable()

        if (contents.isEmpty()) {
            msg(p, "§c§l売りたいアイテムを、上の枠に入れてください")
            returnUntradable()
            resetPreview()
            return
        }

        //ドラッグで中身を変えた場合などは、クリックのイベントが来ない。ここで中身を見比べる
        if (previewed == contents) {
            previewed = null
            previewSerial++
            showButton(previewButton)
            sellItems(p, menu)
            return
        }

        if (previewed != null) {
            msg(p, "§e中身が変わったため、見込みを出し直しました")
        }

        showPreview(contents)
    }

    /** メニューに入っている、取扱いのあるアイテムの個数(銘柄 → 個数) */
    private fun countTradable(): Map<String, Int> {

        val contents = LinkedHashMap<String, Int>()

        for (i in 0 until 45) {

            val item = menu.getItem(i) ?: continue
            if (Button.isButton(item)) continue

            val key = ItemData.getItemData(item)?.itemKey ?: continue
            contents[key] = (contents[key] ?: 0) + item.amount
        }

        return contents
    }

    private fun hasUntradable(): Boolean {
        return (0 until 45).any { i ->
            val item = menu.getItem(i) ?: return@any false
            !Button.isButton(item) && !item.type.isAir && ItemData.getItemData(item) == null
        }
    }

    /** 取扱いのないアイテムを、現物のまま返す */
    private fun returnUntradable() {

        val untradable = mutableListOf<ItemStack>()

        for (i in 0 until 45) {

            val item = menu.getItem(i) ?: continue
            if (Button.isButton(item) || item.type.isAir || ItemData.getItemData(item) != null) continue

            untradable.add(item.clone())
            menu.setItem(i, null)
        }

        if (untradable.isEmpty()) return

        msg(p, "§c§l取扱いのないアイテムは売却できないため返却しました")
        giveBack(untradable, "取扱い外")
    }

    /** 銘柄ごとの板を取得して、売却の見込みを表示する */
    private fun showPreview(contents: Map<String, Int>) {

        previewed = null
        val serial = ++previewSerial
        showButton(loadingButton)

        val estimates = ConcurrentHashMap<String, Estimate>()
        val waiting = AtomicInteger(contents.size)

        contents.forEach { (key, amount) ->

            Market.getOrderBook(key) { book ->

                estimates[key] = estimate(amount, book)

                if (waiting.decrementAndGet() > 0) return@getOrderBook

                Bukkit.getScheduler().runTask(instance, Runnable {
                    //取得している間に中身が変わった・閉じられた場合は、古い結果なので捨てる
                    if (serial == previewSerial) {
                        showEstimates(contents, estimates)
                    }
                })
            }
        }
    }

    //買いの指値に、高い順に売っていった場合の見込み
    private fun estimate(amount: Int, book: OrderBookResponse?): Estimate {

        //取得できなかった場合(取引所に接続できないなど)
        if (book == null) return Estimate(false, 0, 0.0)

        var rest = amount.toLong()
        var proceeds = 0.0

        //買いの指値は、高い順(約定していく順)に並んでいる
        for (level in book.buy.orEmpty()) {

            if (rest <= 0) break

            val trade = minOf(rest, level.lot)

            proceeds += trade * level.price
            rest -= trade
        }

        return Estimate(true, (amount - rest).toInt(), proceeds)
    }

    /** メインスレッドで実行する */
    private fun showEstimates(contents: Map<String, Int>, estimates: Map<String, Estimate>) {

        if (estimates.values.none { it.known }) {
            msg(p, "§c§l売却の見込みを取得できませんでした。時間をおいて、もう一度お試しください")
            showButton(previewButton)
            return
        }

        val lines = mutableListOf<String>()

        contents.entries.take(MAX_LINES).forEach { (key, amount) ->

            val estimate = estimates[key]

            lines.add(when {
                estimate == null || !estimate.known ->
                    "§f$key ${amount}個 §7→ §c見込みを取得できません"

                estimate.sold == 0 ->
                    "§f$key ${amount}個 §7→ §c買い注文がないため売れません"

                estimate.sold < amount ->
                    "§f$key ${amount}個 §7→ §e${estimate.sold}個売却 §a${format(estimate.proceeds)}円 " +
                            "§c(残り${amount - estimate.sold}個はアイテムバンクへ)"

                else ->
                    "§f$key ${amount}個 §7→ §e${estimate.sold}個売却 §a${format(estimate.proceeds)}円"
            })
        }

        if (contents.size > MAX_LINES) {
            lines.add("§7ほか${contents.size - MAX_LINES}銘柄")
        }

        if (hasUntradable()) {
            lines.add("§7取扱いのないアイテムは、売らずに返却します")
        }

        val total = estimates.values.sumOf { it.proceeds }

        //1個も売れない場合は、売却に進ませない(押すと、売れないままアイテムバンクに入るだけになる)
        if (estimates.values.none { it.sold > 0 }) {
            noBuyerButton.title("§c§l買い注文がないため、売れるアイテムがありません")
            noBuyerButton.lore(lines + listOf(
                "",
                "§eメニューを閉じると、アイテムは手元に戻ります"
            ))
            showButton(noBuyerButton)
            return
        }

        confirmButton.title("§a§lもう一度クリックして売却する §e§l(見込み ${format(total)}円)")
        confirmButton.lore(lines + listOf(
            "",
            "§a受け取りの見込み: §e§l${format(total)}円",
            "§7見込みの金額です。他の人の取引で変わることがあります",
            "§7売れなかった分は、アイテムバンク(/mib)に保存されます",
            "§e中身を変えると、見込みを出す所からやり直しになります"
        ))
        showButton(confirmButton)

        previewed = contents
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

    private companion object {
        //ボタンの説明に並べる銘柄の数の上限。多すぎると画面に収まらない
        const val MAX_LINES = 12
    }

}
