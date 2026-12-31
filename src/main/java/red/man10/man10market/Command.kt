package red.man10.man10market

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player
import red.man10.man10itembank.ItemData
import red.man10.man10itembank.service.MarketServiceClient
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import red.man10.man10market.Util.prefix
import red.man10.man10market.map.PriceMap
import red.man10.man10market.menu.BuyMenu
import red.man10.man10market.menu.MainMenu
import red.man10.man10market.menu.SellMenu
import java.time.format.DateTimeFormatter
import java.util.*

object Command : CommandExecutor, TabCompleter {

    const val OP = "market.op"
    const val USER = "market.user"
    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private const val UNAVAILABLE = "§c§l${MarketServiceClient.UNAVAILABLE_MESSAGE}"

    private val USER_COMMANDS = listOf(
        "price", "allprice", "smallboard", "marketbuy", "marketsell", "orderbuy", "ordersell", "ordercancel",
        "showorder", "notify", "sellmenu", "buymenu",
    )

    /** 2つ目の引数が銘柄名のコマンド */
    private val ITEM_COMMANDS = setOf("price", "smallboard", "marketbuy", "marketsell", "orderbuy", "ordersell", "buymenu")

    private val OP_COMMANDS = listOf(
        "status", "on", "off", "showorder", "orderrank", "ordertotal", "map", "bankfailures", "repay", "resolve",
    )

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {

        if (label != "mce")return false

        //開閉の状態はサービスが持っており、Man10ItemBank が一定間隔で取得している
        if (!sender.hasPermission(OP)) {

            //起動してから一度もサービスに繋がっていない間は、開いているかどうかが分からない
            if (!ItemData.isMarketStateKnown) {
                sender.sendMessage(prefix + UNAVAILABLE)
                return true
            }

            if (!ItemData.isMarketOpen) {
                sender.sendMessage("${prefix}§c§l現在取引所は閉場しております")
                return true
            }
        }

        if (args.isEmpty()) {
            if (sender !is Player) return false
            if (!sender.hasPermission(USER)) {
                msg(sender,"§c§lマーケットにアクセスする権限がありません")
                return false
            }
            MainMenu(sender, 0).open()
            return true
        }

        when (args[0]) {

            "op" -> {

                if (!sender.hasPermission(OP)) return false

                //OPヘルプ
                if (args.size == 1) {

                    sender.sendMessage("§l/mce op status : 取引所の状態(接続、銀行、市場の開閉、入金の失敗)")
                    sender.sendMessage("§l/mce op on : Open market to public.")
                    sender.sendMessage("§l/mce op off : Close market to public.")
                    sender.sendMessage("§l/mce op showorder <uuid> [readonly] : Show orders you select.(readonly: 取り消しの[X]を出さない)")
                    sender.sendMessage("§l/mce op orderrank [ページ] : 指値買いの額(預かっているお金)の多いプレイヤー")
                    sender.sendMessage("§l/mce op ordertotal : サーバー全体の指値の合計と、銘柄ごとの内訳")
                    sender.sendMessage("§l/mce op map <銘柄名> : Get price map.")
                    sender.sendMessage("§l/mce op bankfailures : Show payouts that failed to reach the bank.")
                    sender.sendMessage("§l/mce op repay <取引番号|all> [confirm] : 入金に失敗した代金を払い直す")
                    sender.sendMessage("§l/mce op resolve <取引番号> : サービスの外で入金した入金失敗を、対応済みにする")

                    return true
                }

                when (args[1]) {

                    //開閉はサービスに伝える。全てのゲームサーバーに反映される
                    "off" -> Market.setMarketOpen(sender, false)

                    "on" -> Market.setMarketOpen(sender, true)

                    "showorder" -> {

                        //readonly は、集計の一覧(orderrank)から開いた時に付く。見ている時に、押し間違えて取り消さないようにする
                        if (args.size !in 3..4 || (args.size == 4 && args[3] != "readonly")) {
                            sender.sendMessage("§l/mce op showorder <uuid> [readonly]")
                            return true
                        }

                        val uuid = runCatching { UUID.fromString(args[2]) }.getOrNull()

                        if (uuid == null) {
                            sender.sendMessage("§c§lUUIDの形式が正しくありません")
                            return true
                        }

                        val cancelable = args.size == 3

                        Market.getUserOrderList(uuid) { orders ->

                            if (orders == null) {
                                sender.sendMessage(prefix + UNAVAILABLE)
                                return@getUserOrderList
                            }

                            orders.forEach { sender.sendMessage(orderLine(it, withItem = true, cancelable = cancelable)) }

                            val totalBuy = orders.filter { it.buy }.sumOf { it.price * it.lot }
                            val totalSell = orders.filter { it.sell }.sumOf { it.price * it.lot }

                            sender.sendMessage("§l指値買い総額:${format(totalBuy)}")
                            sender.sendMessage("§l指値売り総額:${format(totalSell)}")
                        }

                        return true
                    }

                    "orderrank" -> OrderAudit.showRanking(sender, args.getOrNull(2)?.toIntOrNull() ?: 1)

                    "ordertotal" -> OrderAudit.showTotal(sender)

                    "status" -> StatusReport.show(sender)

                    "bankfailures" -> BankFailures.showAll(sender)

                    "repay" -> {

                        val target = args.getOrNull(2)

                        if (target == "all") {
                            BankFailures.repayAll(sender)
                            return true
                        }

                        val executionId = target?.toIntOrNull()

                        if (executionId == null || args.size > 4 || (args.size == 4 && args[3] != "confirm")) {
                            sender.sendMessage("§l/mce op repay <取引番号|all> [confirm]")
                            return true
                        }

                        BankFailures.repay(sender, executionId, force = args.size == 4)
                    }

                    "resolve" -> {

                        val executionId = args.getOrNull(2)?.toIntOrNull()

                        if (args.size != 3 || executionId == null) {
                            sender.sendMessage("§l/mce op resolve <取引番号>")
                            return true
                        }

                        BankFailures.resolve(sender, executionId)
                    }

                    "map" -> {

                        if (sender !is Player) return false

                        if (args.size != 3) {
                            sender.sendMessage("§l/mce op map <銘柄名>")
                            return true
                        }

                        PriceMap.getPriceMap(sender, args[2])

                    }

                }

            }

            "price" -> {

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) {
                    msg(sender,"§c§lマーケットにアクセスする権限がありません")
                    return false
                }

                if (args.size != 2) {
                    msg(sender, "§c§l/mce price <銘柄名>")
                    return true
                }

                showOrderBook(sender, args[1])

                return true
            }

            "notify" -> { //mce notify <on/off>

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                when (args.getOrNull(1)) {

                    "on" -> {
                        MarketNotice.setEnabled(sender, true)
                        msg(sender, "§a§l価格の全体通知を受け取ります")
                    }

                    "off" -> {
                        MarketNotice.setEnabled(sender, false)
                        msg(sender, "§e§l価格の全体通知を受け取りません§f(/mce notify on で戻せます)")
                    }

                    else -> {
                        val state = if (MarketNotice.isEnabled(sender)) "§a受け取る" else "§e受け取らない"
                        msg(sender, "§f価格の全体通知: §l$state")
                        msg(sender, "§c§l/mce notify <on/off>")
                    }
                }

                return true
            }

            "allprice"->{

                if (!sender.hasPermission(USER)) return false

                Market.getItemIndex().forEach {
                    val price = Market.getPrice(it)
                    sender.sendMessage("$it 価格:${price.price}円 売値:${price.ask}円 買値:${price.bid}円")
                }
            }

            "marketbuy", "marketsell" -> {

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                if (args.size != 3) {
                    msg(sender, "§c§l/mce ${args[0]} <銘柄名> <個数>")
                    return true
                }

                val item = args[1]
                val lot = args[2].toIntOrNull()

                if (lot == null) {
                    msg(sender, "§c§l個数は数字で入力してください")
                    return true
                }

                //個数と金額を見せて、確定のボタンを押してもらってから注文する
                if (args[0] == "marketbuy") MarketConfirm.requestBuy(sender, item, lot)
                else MarketConfirm.requestSell(sender, item, lot)

                return true
            }

            //成行注文の確認のボタン。ID は確認ごとに変わり、手で打つものではないので、補完には出さない
            "marketconfirm", "marketcancel" -> {

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                val id = args.getOrNull(1)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return true

                if (args[0] == "marketconfirm") MarketConfirm.confirm(sender, id) else MarketConfirm.cancel(sender, id)

                return true
            }

            "orderbuy" -> {

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                if (args.size != 4) {
                    msg(sender, "§c§l/mce orderbuy <銘柄名> <単価> <個数>")
                    return true
                }

                val item = args[1]
                val price = args[2].toDoubleOrNull()
                val lot = args[3].toIntOrNull()

                if (price == null) {
                    msg(sender, "§c§l金額は数字で入力してください")
                    return true
                }

                if (lot == null) {
                    msg(sender, "§c§l個数は数字で入力してください")
                    return true
                }

                Market.sendOrderBuy(sender.uniqueId, item, lot, price)

                return true
            }

            "ordersell" -> {

                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                if (args.size != 4) {
                    msg(sender, "§c§l/mce ordersell <銘柄名> <単価> <個数>")
                    return true
                }

                val item = args[1]
                val price = args[2].toDoubleOrNull()
                val lot = args[3].toIntOrNull()

                if (price == null) {
                    msg(sender, "§c§l金額は数字で入力してください")
                    return true
                }

                if (lot == null) {
                    msg(sender, "§c§l個数は数字で入力してください")
                    return true
                }

                Market.sendOrderSell(sender.uniqueId, item, lot, price)

                return true
            }

            "ordercancel" -> {
                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                if (args.size != 2) {
                    msg(sender, "§c§l/mce ordercancel <注文ID>")
                    return true
                }

                val id = args[1].toIntOrNull()

                if (id == null) {
                    msg(sender, "§c§lIDを数字で入力してください")
                    return true
                }

                //運営は誰の注文でも取り消せる
                val uuid: UUID? = if (sender.hasPermission(OP)) null else sender.uniqueId

                Market.cancelOrder(sender, uuid, id)

                return true
            }

            "showorder" -> {
                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) return false

                Market.getUserOrderList(sender.uniqueId) { orders ->

                    if (orders == null) {
                        msg(sender, UNAVAILABLE)
                        return@getUserOrderList
                    }

                    orders.forEach { sender.sendMessage(orderLine(it, withItem = true)) }

                    val totalBuy = orders.filter { it.buy }.sumOf { it.price * it.lot }
                    val totalSell = orders.filter { it.sell }.sumOf { it.price * it.lot }

                    MarketData.getItemEstate(sender.uniqueId) { estate ->

                        msg(sender, "=============================")
                        msg(sender, "§c指値買い総額(注文をとってる金額):§l${format(totalBuy)}円")
                        msg(sender, "§a指値売り総額(売れたらもらえる総額):§l${format(totalSell)}円")
                        msg(sender, "")

                        if (estate != null) {
                            msg(sender, "§b§l所有アイテムの評価額:${format(estate)}円")
                        }
                    }
                }

                return true
            }

            "smallboard" -> {
                if (!sender.hasPermission(USER)) return false

                if (args.size != 2) {
                    sender.sendMessage("§c§l/mce smallboard <銘柄名>")
                    return true
                }

                showSmallOrderBook(sender, args[1])
            }

            "sellmenu" ->{
                if (sender !is Player) return false
                if (!sender.hasPermission(USER)) {
                    msg(sender,"§c§lマーケットにアクセスする権限がありません")
                    return false
                }
                SellMenu(sender).open()
                return true
            }

            "buymenu" ->{ //mce buymenu <id>
                if (sender !is Player) return false

                if (args.size != 2){
                    return true
                }

                if (!sender.hasPermission(USER)) {
                    msg(sender,"§c§lマーケットにアクセスする権限がありません")
                    return false
                }

                BuyMenu(sender,args[1]).open()
                return true

            }


        }

        return false
    }

    /**
     * TAB 補完。一般のコマンドは market.user を、op とその下のコマンドは market.op を持つ人にだけ出す。
     * 候補を出すのは、決まった値のある引数(銘柄名、on/off など)だけで、個数や単価のような自由な値には出さない
     */
    override fun onTabComplete(sender: CommandSender, command: Command, label: String, args: Array<out String>): List<String> {

        val isOp = sender.hasPermission(OP)
        val isUser = sender.hasPermission(USER)

        val candidates = when {
            args.size == 1 -> (if (isUser) USER_COMMANDS else emptyList()) + (if (isOp) listOf("op") else emptyList())
            args[0] == "op" -> if (isOp) opCandidates(args) else emptyList()
            !isUser -> emptyList()
            args.size == 2 && args[0] in ITEM_COMMANDS -> Market.getItemIndex()
            args.size == 2 && args[0] == "notify" -> listOf("on", "off")
            else -> emptyList()
        }

        return candidates.filter { it.startsWith(args.last()) }
    }

    private fun opCandidates(args: Array<out String>): List<String> = when {
        args.size == 2 -> OP_COMMANDS
        args.size == 3 && args[1] == "map" -> Market.getItemIndex()
        args.size == 3 && args[1] == "repay" -> listOf("all")
        //all は、まとめて払い直すので confirm を取らない
        args.size == 4 && args[1] == "repay" && args[2] != "all" -> listOf("confirm")
        args.size == 4 && args[1] == "showorder" -> listOf("readonly")
        else -> emptyList()
    }

    /**
     * 指値注文1件の表示。[X]を押すと取り消す。
     *
     * @param withItem 銘柄名を出すか。複数の銘柄の注文を並べる一覧では出す
     * @param cancelable [X]を出すか
     */
    private fun orderLine(order: Market.OrderData, withItem: Boolean, cancelable: Boolean = true): Component {

        val line = text(
            "$prefix${if (order.buy) "§a§l買" else "§c§l売"} ${if (withItem) "${order.item} " else ""}" +
                    "単価:${format(order.price)} 個数:${order.lot}"
        )
            .hoverEvent(HoverEvent.showText(text("§a§l注文日時:${order.date?.format(dateFormat) ?: "不明"}")))

        return if (cancelable) line.append(text(" §f§l[X]").clickEvent(ClickEvent.runCommand("/mce ordercancel ${order.orderID}"))) else line
    }

    private fun showSmallOrderBook(sender: CommandSender, item: String) {

        Market.getOrderBook(item) { book ->

            if (book == null) {
                sender.sendMessage("存在しない銘柄か、取引所に接続できません")
                return@getOrderBook
            }

            //どちらも、成行注文で約定していく順(売りは安い順、買いは高い順)に並んでいる
            val sell = book.sell.orEmpty()
            val buy = book.buy.orEmpty()

            sender.sendMessage("§a§l==========[ オーダーブック : $item ]==========")
            sender.sendMessage(String.format("§b§l%5s    %5s    %5s", "売数量", "値段", "買数量"))

            if (sell.isEmpty()) {
                sender.sendMessage(String.format("§a§l%8s    %4s", "", "売注文なし"))
            } else {

                //安い方から5つの価格だけを出し、それより高いものは OVER にまとめる
                if (sell.size > 5) {
                    sender.sendMessage(String.format("§e§l%8d    %8s           ", sell.drop(5).sumOf { it.lot }, "OVER"))
                }

                val shown = sell.take(5)

                for (level in shown.reversed()) {
                    val color = if (level == shown.first()) "§a§l" else "§e§l"
                    sender.sendMessage(String.format("${color}%8d    %8s           ", level.lot, format(level.price)))
                }

            }

            if (buy.isEmpty()) {
                sender.sendMessage(String.format("§c§l           %4s    %8s", "買注文なし", ""))
            } else {

                //高い方から5つの価格だけを出し、それより安いものは UNDER にまとめる
                val shown = buy.take(5)

                for (level in shown) {
                    val color = if (level == shown.first()) "§c§l" else "§e§l"
                    sender.sendMessage(String.format("$color           %8s    %8d", format(level.price), level.lot))
                }

                if (buy.size > 5) {
                    sender.sendMessage(String.format("§e§l           %8s    %8d", "UNDER", buy.drop(5).sumOf { it.lot }))
                }

            }
        }

    }

    private fun showOrderBook(p: Player, item: String) {

        Market.getOrderBook(item) { book ->

            if (book == null) {
                msg(p, "存在しない銘柄か、取引所に接続できません")
                return@getOrderBook
            }

            //どちらも、成行注文で約定していく順(売りは安い順、買いは高い順)に並んでいる
            val sell = book.sell.orEmpty()
            val buy = book.buy.orEmpty()

            msg(p, "§a§l==========[ 注文状況: $item ]==========")
            msg(p, String.format("§b§l%5s    %5s    %5s", "売数量", "値段", "買数量"))

            if (sell.isEmpty()) {
                msg(p, String.format("§a§l%8s    %4s", "", "売注文なし"))
            } else {

                for (level in sell.reversed()) {
                    val color = if (level == sell.first()) "§a§l" else "§e§l"
                    msg(p, String.format("${color}%8d    %8s", level.lot, format(level.price)))
                }
            }

            if (buy.isEmpty()) {
                msg(p, String.format("§c§l           %4s    %8s", "買注文なし", ""))
            } else {

                for (level in buy) {
                    val color = if (level == buy.first()) "§c§l" else "§e§l"
                    msg(p, String.format("$color           %8s    %8d", format(level.price), level.lot))
                }
            }

            val totalBuy = buy.sumOf { it.lot }
            val totalSell = sell.sumOf { it.lot }

            msg(p, "§f成り行き注文(現在価格で取引をする)")
            if (sell.isNotEmpty()) {
                p.sendMessage(
                    text("$prefix   §a§n[成行買い注文]§f ${totalSell}個まで購入可能")
                        .clickEvent(ClickEvent.suggestCommand("/mce marketbuy $item "))
                        .hoverEvent(HoverEvent.showText(text("§6§l/mce marketbuy $item <個数>")))
                )
            }
            if (buy.isNotEmpty()) {
                p.sendMessage(
                    text("$prefix   §c§n[成行売り注文]§f ${totalBuy}個まで売却可能")
                        .clickEvent(ClickEvent.suggestCommand("/mce marketsell $item "))
                        .hoverEvent(HoverEvent.showText(text("§6§l/mce marketsell $item <個数>")))
                )
            }
            msg(p, "§f指値注文(価格を指定して注文を予約する)")

            p.sendMessage(
                text("$prefix   §a§n[指値買い注文]")
                    .clickEvent(ClickEvent.suggestCommand("/mce orderbuy $item "))
                    .hoverEvent(HoverEvent.showText(text("§6§l/mce orderbuy $item <購入単価> <個数>")))
            )
            p.sendMessage(
                text("$prefix   §c§n[指値売り注文]")
                    .clickEvent(ClickEvent.suggestCommand("/mce ordersell $item "))
                    .hoverEvent(HoverEvent.showText(text("§6§l/mce ordersell $item <購入単価> <個数>")))
            )

            //チャートのページは作り直すまで使えないので、リンクは出さない
            p.sendMessage(text("$prefix §7§lチャートは準備中です"))

            msg(p, "")

            //この銘柄に、自分が出している指値
            Market.getUserOrderList(p.uniqueId) { orders ->

                val yourOrder = orders.orEmpty().filter { it.item == item }

                if (yourOrder.isEmpty())
                    return@getUserOrderList
                msg(p, "§b§l==========[ 指値注文 ]==========")

                yourOrder.forEach { p.sendMessage(orderLine(it, withItem = false)) }
            }
        }


    }
}
