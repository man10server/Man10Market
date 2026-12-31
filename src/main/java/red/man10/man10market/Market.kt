package red.man10.man10market

import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import red.man10.man10itembank.ItemBankAPI
import red.man10.man10itembank.ItemData
import red.man10.man10itembank.Man10ItemBank
import red.man10.man10itembank.StockResult
import red.man10.man10itembank.service.ApiResult
import red.man10.man10market.Man10Market.Companion.instance
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import red.man10.man10market.Util.prefix
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID


/**
 * 取引処理。
 *
 * 板・約定・代金の出し入れは Man10MarketService が行い、ここは API を呼んで結果をプレイヤーに伝えるだけである。
 * 通信は Man10ItemBank と同じクライアントを使う(接続先と API キーの設定を1か所にするため)。
 *
 * コールバックは、通信用のスレッドから呼ばれる。Bukkit の操作をする場合は、メインスレッドへ移すこと。
 */
object Market {

    private const val PLAYER_NAME_LIMIT = 16
    const val BUY = "Buy"
    const val SELL = "Sell"

    private val client get() = Man10ItemBank.client
    private val sender get() = Man10ItemBank.sender


    //登録されているアイテムの識別名を取得
    fun getItemIndex(): List<String> {
        return ItemBankAPI.getItemIndexList()
    }

    fun getItemNumber(item:String):Int{
        return ItemBankAPI.getItemData(item)?.id?:0
    }

    /**
     * 現在の価格。Man10ItemBank が一定間隔でサービスから取得している値を返す(通信はしない)。
     * 売りの指値が無い時の ask と、買いの指値が無い時の bid は 0。
     */
    fun getPrice(item: String): PriceData {
        val data = ItemBankAPI.getItemData(item) ?: return PriceData(item, 0.0, 0.0)
        return PriceData(item, data.ask, data.bid, data.price)
    }

    /** 銘柄ID。登録されていなければ null */
    private fun itemIdOrNull(item: String): Int? = ItemBankAPI.getItemData(item)?.id

    ////////////////////////////////////////////////////////////
    //      板・注文の取得
    ////////////////////////////////////////////////////////////

    /** 板を取得する(nullは未登録アイテムか、取引所に接続できない場合) */
    fun getOrderBook(item: String, callback: (OrderBookResponse?) -> Unit) {

        val itemId = itemIdOrNull(item)

        if (itemId == null) {
            callback.invoke(null)
            return
        }

        sender.execute {
            val result = client.get("/api/Items/$itemId/orderbook", OrderBookResponse::class.java)
            callback.invoke((result as? ApiResult.Success)?.value)
        }
    }

    /**
     * 普段の1日の出来高(昨日までの7日間の平均)を取得する(nullは取得できない場合)。
     *
     * 日足の日付は DB サーバーの時計(UTC)で区切られているので、今日の日付も UTC で求める。
     * 今日の足と、取引の無い日の足が無いことを見込んで、少し多めに取得する。
     */
    fun getDailyVolume(itemId: Int, callback: (Double?) -> Unit) {

        sender.execute {
            val result = client.get("/api/Items/$itemId/candles?timeframe=Day&limit=${DailyVolume.DAYS + 2}", CandleListResponse::class.java)
            val candles = (result as? ApiResult.Success)?.value?.candles
            callback.invoke(candles?.let { DailyVolume.average(it, LocalDate.now(ZoneOffset.UTC)) })
        }
    }

    /** プレイヤーが出している指値注文を取得する(nullは取引所に接続できない場合) */
    fun getUserOrderList(uuid: UUID, callback: (List<OrderData>?) -> Unit) {

        sender.execute {

            val result = client.get("/api/Orders/player/$uuid", PlayerOrdersResponse::class.java)

            if (result !is ApiResult.Success) {
                callback.invoke(null)
                return@execute
            }

            callback.invoke(result.value.orders.orEmpty().map {
                OrderData(
                    uuid,
                    it.orderId,
                    it.itemKey,
                    it.price,
                    it.lot,
                    it.side == BUY,
                    it.side == SELL,
                    runCatching { LocalDateTime.parse(it.entryDate) }.getOrNull()
                )
            })
        }
    }

    ////////////////////////////////////////////////////////////
    //      成行注文
    ////////////////////////////////////////////////////////////

    /**
     * 成行買い。代金は銀行から引き落とされ、買ったアイテムはアイテムバンクに入る。
     *
     * @param sendInventory 買ったアイテムを、アイテムバンクから取り出してインベントリに渡すか
     */
    fun sendMarketBuy(uuid: UUID, item: String, lot: Int, sendInventory: Boolean = false) {

        val p = Bukkit.getPlayer(uuid) ?: return
        val itemId = checkMarketOrder(p, item, lot) ?: return

        postMarketOrder(item, marketOrder(p, itemId, BUY, lot)) { result ->

            if (result !is ApiResult.Success) {
                msg(p, errorText(result))
                return@postMarketOrder
            }

            showMarketResult(p, result.value)

            if (sendInventory) {
                deliverToInventory(p, item, itemId, result.value.filledAmount)
            }
        }
    }

    /** 成行売り。売るアイテムはアイテムバンクから引かれ、代金は銀行に入る */
    fun sendMarketSell(uuid: UUID, item: String, lot: Int) {

        val p = Bukkit.getPlayer(uuid) ?: return
        val itemId = checkMarketOrder(p, item, lot) ?: return

        postMarketOrder(item, marketOrder(p, itemId, SELL, lot)) { result ->

            if (result is ApiResult.Success) {
                showMarketResult(p, result.value)
            } else {
                msg(p, errorText(result))
            }
        }
    }

    /** 成行注文を出せる内容かを確かめ、銘柄IDを返す。出せなければ、理由を伝えて null を返す */
    fun checkMarketOrder(p: Player, item: String, lot: Int): Int? {

        if (lot <= 0) {
            msg(p, "§c§l最低注文個数は1個です")
            return null
        }

        val itemId = itemIdOrNull(item)

        if (itemId == null) {
            msg(p, "§c§l存在しないアイテムです")
        }

        return itemId
    }

    /** 成行注文の要求。requestId はここで決まり、同じ要求を何度送っても、実行されるのは1回だけになる */
    fun marketOrder(p: Player, itemId: Int, side: String, lot: Int): MarketOrderBody =
        MarketOrderBody(UUID.randomUUID(), p.uniqueId, p.name.take(PLAYER_NAME_LIMIT), itemId, side, lot)

    fun postMarketOrder(item: String, body: MarketOrderBody, onDone: (ApiResult<MarketOrderResponse>) -> Unit) {

        val action = if (body.side == BUY) "成行買い" else "成行売り"

        sender.post(
            "$action uuid=${body.uuid} item=$item lot=${body.amount} requestId=${body.requestId}",
            "/api/Orders/market", body, MarketOrderResponse::class.java, onDone
        )
    }

    /** 成立した成行注文の結果を伝える */
    fun showMarketResult(p: Player, order: MarketOrderResponse) {

        if (order.side == BUY) showBought(p, order) else showSold(p, order)

        showBankFailures(p, order.bankFailures)
    }

    private fun showBought(p: Player, order: MarketOrderResponse) {

        msg(p, "§e銀行から${format(order.totalPrice)}円支払いました")
        msg(p, "§e§l${order.filledAmount}個購入")

        val rest = order.requestedAmount - order.filledAmount

        if (rest > 0) {
            when (order.stopReason) {
                "InsufficientFunds" -> msg(p, "§c§l銀行の残高が足りないため、残りの${rest}個は購入できませんでした")
                else -> msg(p, "§c§l売り注文が無くなったため、残りの${rest}個は購入できませんでした")
            }
        }
    }

    private fun showSold(p: Player, order: MarketOrderResponse) {

        msg(p, "§e§l${order.filledAmount}個売却")

        //入金に失敗した分は「追加された」と伝えない(showBankFailures で、失敗したことを伝える)
        val paid = order.totalPrice - failedAmount(order.bankFailures)

        if (paid > 0) {
            msg(p, "§e銀行に${format(paid)}円追加されました")
        }

        val rest = order.requestedAmount - order.filledAmount

        if (rest > 0) {
            when (order.stopReason) {
                "InsufficientStock" -> msg(p, "§c§lアイテムバンクの在庫が足りないため、残りの${rest}個は売却できませんでした")
                else -> msg(p, "§c§l買い注文が無くなったため、残りの${rest}個は売却できませんでした(アイテムバンクに残っています)")
            }
        }
    }

    /**
     * 買ったアイテムを、アイテムバンクから取り出してインベントリに渡す。
     *
     * 買ったアイテムは必ず一度アイテムバンクに入る。そこから取り出して渡す形にしておけば、
     * 途中で通信が切れても、アイテムはアイテムバンクに残る。
     */
    private fun deliverToInventory(p: Player, item: String, itemId: Int, amount: Int) {

        Bukkit.getScheduler().runTask(instance, Runnable {

            //入る個数を先に数え、入る分だけをアイテムバンクから取り出す。
            //空きスロットの有無だけで判断すると、同じアイテムの半端なスタックに入る分まで渡せなくなる
            val template = ItemBankAPI.getItemData(item)?.item
            val deliver = if (template == null || !p.isOnline) 0 else minOf(amount, countSpace(p, template))

            if (deliver <= 0) {
                msg(p, "§cインベントリに空きがないため、アイテムバンク(/mib)に収納しました")
                return@Runnable
            }

            if (deliver < amount) {
                msg(p, "§cインベントリに入り切らない${amount - deliver}個は、アイテムバンク(/mib)に収納しました")
            }

            ItemData.changeItemAmount(p.uniqueId, p.uniqueId, itemId, -deliver, "TakeItem") { taken ->

                if (taken !is StockResult.Updated) {
                    msg(p, "§c購入したアイテムを取り出せなかったため、アイテムバンク(/mib)に収納しました")
                    return@changeItemAmount
                }

                Bukkit.getScheduler().runTask(instance, Runnable { giveItem(p, item, itemId, deliver) })
            }
        })
    }

    /** インベントリ(防具とオフハンドを除く36枠)に、そのアイテムがあと何個入るか */
    private fun countSpace(p: Player, template: ItemStack): Int {

        val max = template.maxStackSize.coerceAtLeast(1)
        var space = 0

        for (stack in p.inventory.storageContents) {
            when {
                stack == null || stack.type.isAir -> space += max
                stack.isSimilar(template) -> space += (max - stack.amount).coerceAtLeast(0)
            }
        }

        return space
    }

    //メインスレッドで実行する。渡せなかった分はアイテムバンクへ戻す
    private fun giveItem(p: Player, item: String, itemId: Int, amount: Int) {

        val template = ItemBankAPI.getItemData(item)?.item

        var failed = amount

        if (template != null && p.isOnline) {

            failed = 0
            var rest = amount
            val max = template.maxStackSize.coerceAtLeast(1)

            while (rest > 0) {
                val stack = template.clone()
                stack.amount = minOf(rest, max)
                rest -= stack.amount
                p.inventory.addItem(stack).values.forEach { failed += it.amount }
            }
        }

        if (failed == 0) return

        msg(p, "§cインベントリに入り切らなかった${failed}個は、アイテムバンク(/mib)に収納しました")

        ItemData.changeItemAmount(p.uniqueId, p.uniqueId, itemId, failed, "ReturnItem") { returned ->
            if (returned !is StockResult.Updated) {
                instance.logger.severe(
                    "渡せなかったアイテムをアイテムバンクへ戻せませんでした " +
                            "player=${p.name} uuid=${p.uniqueId} item=$item amount=$failed"
                )
            }
        }
    }

    ////////////////////////////////////////////////////////////
    //      指値注文
    ////////////////////////////////////////////////////////////

    /** 指値買い。数量 × 価格を銀行から引き落として預ける */
    fun sendOrderBuy(uuid: UUID, item: String, lot: Int, price: Double) {

        val p = Bukkit.getPlayer(uuid) ?: return
        val itemId = itemIdOrNull(item)

        if (itemId == null) {
            msg(p, "§c§l登録されていないアイテムです")
            return
        }

        if (!checkLimitOrder(p, lot, price)) return

        //価格の規則はサービスが最終的に判定する。ここでは、手元の価格で分かる範囲を先に伝える
        val nowPrice = getPrice(item)

        //売値より高い指値入れられない(売りの指値が無い時は制限しない)
        if (nowPrice.ask != 0.0 && price >= nowPrice.ask) {
            msg(p, "§c§l売値(${format(nowPrice.ask)}円)より安い値段に設定してください")
            return
        }

        val body = LimitOrderBody(UUID.randomUUID(), uuid, p.name.take(PLAYER_NAME_LIMIT), itemId, BUY, lot, price.toLong())

        sender.post(
            "指値買い uuid=$uuid item=$item lot=$lot price=${body.price} requestId=${body.requestId}",
            "/api/Orders/limit", body, LimitOrderResponse::class.java
        ) { result ->

            when {
                result is ApiResult.Success ->
                    msg(p, "§b§l指値買§e§lを発注しました")

                result is ApiResult.Rejected && result.code == "InsufficientFunds" ->
                    msg(p, "§c§l銀行の残高が足りません！(必要金額:${format(lot * price)})")

                else -> msg(p, errorText(result))
            }
        }
    }

    /** 指値売り。数量をアイテムバンクから引いて預ける */
    fun sendOrderSell(uuid: UUID, item: String, lot: Int, price: Double) {

        val p = Bukkit.getPlayer(uuid) ?: return
        val itemId = itemIdOrNull(item)

        if (itemId == null) {
            msg(p, "§c§l登録されていないアイテムです")
            return
        }

        if (!checkLimitOrder(p, lot, price)) return

        val nowPrice = getPrice(item)

        //買値より安い指値を入れれない
        if (price <= nowPrice.bid) {
            msg(p, "§c§l買値(${format(nowPrice.bid)}円)より高い値段に設定してください")
            return
        }

        //相場の不正対策
        if (price > nowPrice.bid * 10 && nowPrice.bid != 0.0 && nowPrice.ask == 0.0) {
            msg(p, "§c§l売り注文がない状態で買値の10倍以上の価格は注文できません")
            return
        }

        val body = LimitOrderBody(UUID.randomUUID(), uuid, p.name.take(PLAYER_NAME_LIMIT), itemId, SELL, lot, price.toLong())

        sender.post(
            "指値売り uuid=$uuid item=$item lot=$lot price=${body.price} requestId=${body.requestId}",
            "/api/Orders/limit", body, LimitOrderResponse::class.java
        ) { result ->

            when {
                result is ApiResult.Success ->
                    msg(p, "§c§l指値売§e§lを発注しました")

                result is ApiResult.Rejected && result.code == "InsufficientStock" ->
                    msg(p, "§c§lアイテムバンクの在庫が足りません！")

                else -> msg(p, errorText(result))
            }
        }
    }

    private fun checkLimitOrder(p: Player, lot: Int, price: Double): Boolean {

        if (lot <= 0) {
            msg(p, "§c§l注文数を1個以上にしてください")
            return false
        }

        if (price < 1.0) {
            msg(p, "§c§l値段を1円以上にしてください")
            return false
        }

        if (price != price.toLong().toDouble()) {
            msg(p, "§c§l少数以下の設定はできません")
            return false
        }

        return true
    }

    /**
     * 指値の削除。板に残っていた分について、買いは代金が銀行へ返金され、売りはアイテムがアイテムバンクへ戻る。
     *
     * @param requester 結果を伝える相手
     * @param uuid 取り消しを求めたプレイヤー。本人の注文しか取り消せない。運営による取り消しでは null
     */
    fun cancelOrder(requester: CommandSender, uuid: UUID?, id: Int) {

        val body = CancelOrderBody(
            UUID.randomUUID(),
            uuid,
            uuid?.let { (Bukkit.getPlayer(it)?.name ?: Bukkit.getOfflinePlayer(it).name ?: it.toString()).take(PLAYER_NAME_LIMIT) },
        )

        sender.post(
            "指値取り消し orderId=$id uuid=$uuid requestId=${body.requestId}",
            "/api/Orders/$id/cancel", body, CancelOrderResponse::class.java
        ) { result ->

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + errorText(result))
                return@post
            }

            val canceled = result.value

            if (canceled.side == BUY) {

                //返金に失敗した分は「返金した」と伝えない(取り消し自体は成立している)
                val refunded = canceled.refundAmount - failedAmount(canceled.bankFailures)

                if (refunded > 0) {
                    requester.sendMessage("$prefix§e§l${canceled.itemKey}の指値買いを取り消し、${format(refunded)}円を銀行に返金しました")
                } else {
                    requester.sendMessage("$prefix§e§l${canceled.itemKey}の指値買いを取り消しました")
                }
            } else {
                requester.sendMessage("$prefix§e§l${canceled.itemKey}の指値売りを取り消し、${canceled.amount}個をアイテムバンクに戻しました")
            }

            showBankFailures(requester, canceled.bankFailures)
        }
    }

    ////////////////////////////////////////////////////////////
    //      市場の開閉
    ////////////////////////////////////////////////////////////

    /** 市場を開閉する。開閉はサービスが持っているので、全てのゲームサーバーに反映される */
    fun setMarketOpen(requester: CommandSender, open: Boolean) {

        val path = if (open) "/api/Market/open" else "/api/Market/close"

        //本文は要らない操作だが、形式を揃えるため空のオブジェクトを送る。何度実行しても結果は同じ
        sender.post("市場の開閉 open=$open", path, emptyMap<String, String>(), MarketStateResponse::class.java) { result ->

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + errorText(result))
                return@post
            }

            requester.sendMessage(if (result.value.marketOpen) "§l市場オープン" else "§l市場クローズ")
        }
    }

    ////////////////////////////////////////////////////////////
    //      結果の表示
    ////////////////////////////////////////////////////////////

    /** 失敗の内容を、プレイヤーに見せる文にする */
    fun errorText(result: ApiResult<*>): String = when (result) {

        is ApiResult.Rejected ->
            if (result.code == "RefundFailed") {
                //出金した後に処理が失敗し、返金もできなかった。運営が銀行側で確認して対応する
                instance.logger.severe(
                    "取引に失敗し、返金にも失敗しました uuid=${result.details["uuid"]} amount=${result.details["amount"]} " +
                            "bankRequestId=${result.details["bankRequestId"]} cause=${result.details["cause"]}"
                )
                "§c§l取引に失敗し、${result.details["amount"]?.toDoubleOrNull()?.let { format(it) } ?: "?"}円の返金にも失敗しました。" +
                        "運営に連絡してください(照会番号:${result.details["bankRequestId"] ?: "不明"})"
            } else {
                "§c§l${result.message}"
            }

        is ApiResult.NotSent -> "§c§l${result.message}"
        is ApiResult.Unknown -> "§c§l${result.message}"
        is ApiResult.Success -> ""
    }

    /** 銀行に入金できなかった金額の合計 */
    private fun failedAmount(failures: List<BankFailureResponse>?): Double =
        failures.orEmpty().sumOf { it.amount }

    /**
     * 取引は成立したが、代金や返金を銀行に入金できなかった場合に、その内容を伝える。
     * サービスが自動で払い直すので、届かなかった場合だけ運営に連絡してもらう。
     */
    private fun showBankFailures(requester: CommandSender, failures: List<BankFailureResponse>?) {

        failures.orEmpty().forEach {
            requester.sendMessage(
                "$prefix§c§l${format(it.amount)}円を銀行に入金できませんでした。§c自動で払い直します" +
                        "(数時間たっても届かない場合は、運営に連絡してください。取引番号:${it.executionId})"
            )
            instance.logger.severe(
                "銀行への入金に失敗しました executionId=${it.executionId} uuid=${it.uuid} " +
                        "amount=${it.amount} bankRequestId=${it.bankRequestId}"
            )
        }
    }

    data class OrderData(
        var uuid: UUID,
        var orderID: Int,
        var item: String,
        var price: Double,
        var lot: Int,
        var buy: Boolean,
        var sell: Boolean,
        var date: LocalDateTime?

    )

    data class PriceData(
        var item: String,
        var ask: Double,
        var bid: Double,
        var price: Double = (ask + bid) / 2
    )

}
