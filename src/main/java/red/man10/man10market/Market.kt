package red.man10.man10market

import org.bukkit.Bukkit
import red.man10.man10itembank.ItemBankAPI
import red.man10.man10market.Man10Market.Companion.bankAPI
import red.man10.man10market.Man10Market.Companion.db
import red.man10.man10market.Man10Market.Companion.instance
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import red.man10.man10market.util.Database
import red.man10.man10market.util.DbResult
import red.man10.man10market.util.executeQuery
import red.man10.man10market.util.executeUpdate
import red.man10.man10market.util.mapRows
import red.man10.man10market.util.valueOrNull
import java.sql.ResultSet
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import kotlin.math.floor


/**
 * 取引処理
 */
object Market {

    //停止時にキューを捌き切るまで待つ上限
    private const val SHUTDOWN_TIMEOUT_MS = 10_000L

    //停止要求に気づくまでの間隔
    private const val POLL_INTERVAL_MS = 200L

    private val transactionQueue = LinkedBlockingQueue<(db: Database) -> Unit>()
    private var transactionThread = Thread { }

    @Volatile
    private var running = false

    private val priceCache = ConcurrentHashMap<String, PriceData>()

    init {
        runTransactionQueue()
        //キャッシュ読み込み。DBアクセスを含むのでキューに載せる
        addJob { getItemIndex().forEach { syncLogTick(it, 0) } }
    }


    //登録されているアイテムの識別名を取得
    fun getItemIndex(): List<String> {
        return ItemBankAPI.getItemIndexList()
    }

    fun getItemNumber(item:String):Int{
        return ItemBankAPI.getItemData(item)?.id?:0
    }

    //取引アイテムかどうか
    private fun isMarketItem(item: String): Boolean {
        return getItemIndex().contains(item)
    }

    fun getPrice(item: String): PriceData {
        return priceCache[item] ?: PriceData(item, 0.0, 0.0)
    }


    //価格変更があったら呼び出す
    //TickテーブルにTick履歴の書き込み
    private fun syncLogTick(item: String, volume: Int) {

        val ask: Double
        val bid: Double

        val list = syncGetOrderList(item)

        if (list.isNullOrEmpty()) {
            return
        }

        val sell = list.filter { f -> f.sell }
        val buy = list.filter { f -> f.buy }

        ask = if (sell.isEmpty()) 0.0 else sell.minOf { it.price }
        bid = if (buy.isEmpty()) 0.0 else buy.maxOf { it.price }

        //nullの場合は現在の価格を
        if (priceCache[item] == null) {
            priceCache[item] = PriceData(item, ask, bid)
        }
        val cache = priceCache[item]!!

        //出来高がなく、価格変更がない場合はTickを生成しない
        if (volume == 0 && (cache.ask == ask && cache.bid == bid)) {
            priceCache[item] = PriceData(item, ask, bid)
            ItemBankAPI.setItemPrice(item, bid, ask)
            return
        }

        //キャッシング
        priceCache[item] = PriceData(item, ask, bid)
        ItemBankAPI.setItemPrice(item, bid, ask)

        db.update(
            "INSERT INTO tick_table (item_id, date, bid, ask, volume) VALUES (?, DEFAULT, ?, ?, ?)",
            item, bid, ask, volume
        )

        //Tickイベント
        MarketData.tickEvent(item,cache,volume)
    }

    //取引があったら呼ぶ
    private fun syncRecordLog(uuid: UUID, item: String, amount: Int, price: Double, type: String) {

        val p = Bukkit.getOfflinePlayer(uuid)

        db.update(
            "INSERT INTO execution_log (player, uuid, item_id, amount, price, exe_type, datetime) " +
                    "VALUES (?, ?, ?, ?, ?, ?, DEFAULT)",
            p.name, uuid, item, amount, amount * price, type
        )
    }

    private fun readOrder(rs: ResultSet): OrderData = OrderData(
        UUID.fromString(rs.getString("uuid")),
        rs.getInt("id"),
        rs.getString("item_id"),
        rs.getDouble("price"),
        rs.getInt("lot"),
        rs.getInt("buy") == 1,
        rs.getInt("sell") == 1,
        rs.getDate("entry_date")
    )

    //指値注文を取得する(nullは未登録アイテムかDB障害)
    @Synchronized
    private fun syncGetOrderList(item: String): List<OrderData>? {

        if (!isMarketItem(item))
            return null

        return db.query("select * from order_table where item_id = ?", item) { rs ->
            rs.mapRows { readOrder(it) }
        }.valueOrNull()
    }

    fun getOrderList(item: String, callback: (List<OrderData>?) -> Unit) {
        transactionQueue.add { callback.invoke(syncGetOrderList(item)) }
    }

    fun getUserOrderList(uuid: UUID, callback: (List<OrderData>) -> Unit) {

        transactionQueue.add {

            val list = db.query("select * from order_table where uuid = ?", uuid) { rs ->
                rs.mapRows { readOrder(it) }
            }.valueOrNull() ?: emptyList()

            callback.invoke(list)
        }
    }


    //成り行き注文
    fun sendMarketBuy(uuid: UUID, item: String, lot: Int, sendInventory: Boolean = false) {

        transactionQueue.add {
            val p = Bukkit.getPlayer(uuid) ?: return@add

            if (lot <= 0) {
                msg(p, "§c§l最低注文個数は1個です")
                return@add
            }

            if (!isMarketItem(item)) {
                msg(p, "§c§l存在しないアイテムです")
                return@add
            }

            //安い順に売り注文を並べる
            var firstOrder: OrderData?

            //残り個数
            var remainAmount = lot

            while (remainAmount > 0) {

                //売り指値の最安値を取得
                firstOrder = syncGetOrderList(item)?.filter { it.sell }?.minByOrNull { it.price }

                //指値が亡くなった
                if (firstOrder == null) {
                    msg(p, "§c§l現在このアイテムの注文はありません")
                    return@add
                }

                //このループで取引する数量
                val tradeAmount = if (firstOrder.lot > remainAmount) remainAmount else firstOrder.lot

                val payment = tradeAmount * firstOrder.price

                if (!Man10Market.vault.withdraw(p, payment)){
                    msg(p, "§c§l§n電子マネー§c§lの残高が足りません！")
                    return@add
                }

                msg(p, "§e電子マネーから${format(payment)}円支払いました")

                //約定できなかった分は必ず払い戻す(旧実装は支払ったまま同じ注文を引き直していた)
                when (syncTradeOrder(firstOrder.orderID, tradeAmount)) {

                    is TradeResult.Traded -> Unit

                    TradeResult.Unavailable -> {
                        Man10Market.vault.deposit(p, payment)
                        msg(p, "§e注文が入れ違いになったため、${format(payment)}円を返金してやり直します")
                        continue
                    }

                    TradeResult.Error -> {
                        Man10Market.vault.deposit(p, payment)
                        msg(p, "§c§l取引に失敗したため${format(payment)}円を返金しました。しばらくしてからやり直してください")
                        return@add
                    }
                }

                if (sendInventory) {
                    val itemData = ItemBankAPI.getItemData(item)!!
                    val itemStack = itemData.item!!.clone()
                    itemStack.amount = tradeAmount

                    if (p.inventory.firstEmpty() == -1) {
                        msg(p, "§cインベントリに空きがないため、アイテムバンク(/mib)に収納しました")
                        depositItem(uuid, item, tradeAmount, "成行買いの受け取り")
                    } else {
                        Bukkit.getScheduler().runTask(instance, Runnable {
                            p.inventory.addItem(itemStack)
                            Bukkit.getLogger().info("item:$itemStack hash:${itemStack.hashCode()}")
                        })
                    }

                } else {
                    depositItem(uuid, item, tradeAmount, "成行買いの受け取り")
                }

                remainAmount -= tradeAmount

                msg(p, "§e§l${tradeAmount}個購入")
                syncRecordLog(uuid, item, tradeAmount, firstOrder.price, "成行買い")
                syncLogTick(item, tradeAmount)
            }
        }
    }

    fun sendMarketSell(uuid: UUID, item: String, lot: Int) {

        transactionQueue.add {

            val p = Bukkit.getPlayer(uuid)?:return@add

            if (lot <= 0) {
                msg(p, "§c§l最低注文個数は1個です")
                return@add
            }

            if (!isMarketItem(item)) {
                msg(p, "§c§l存在しないアイテムです")
                return@add
            }

            //高い順に買い注文を並べる
            var firstOrder: OrderData?

            //残り個数
            var remainAmount = lot

            while (remainAmount > 0) {

                //買い指値の最高値
                firstOrder = syncGetOrderList(item)?.filter { it.buy }?.maxByOrNull { it.price }

                //指値が亡くなった
                if (firstOrder == null) {
                    msg(p, "§c§l現在このアイテムの注文はありません")
                    return@add
                }

                //このループで取引する数量
                val tradeAmount = if (firstOrder.lot > remainAmount) remainAmount else firstOrder.lot

                val lock = Lock()

                var result: Int? = null

                ItemBankAPI.takeItemAmount(uuid, uuid, item, tradeAmount) {
                    result = it
                    lock.unlock()
                }

                lock.lock()

                if (result == null) {
                    msg(p, "§c§lアイテムバンクの在庫が足りません！")
                    return@add
                }

                //取り出したあとに約定できなかった場合は必ず戻す(旧実装は取り出したまま中断していた)
                when (syncTradeOrder(firstOrder.orderID, tradeAmount)) {

                    is TradeResult.Traded -> Unit

                    TradeResult.Unavailable -> {
                        depositItem(uuid, item, tradeAmount, "成行売りの入れ違いによる返却")
                        msg(p, "§e注文が入れ違いになったためやり直します")
                        continue
                    }

                    TradeResult.Error -> {
                        depositItem(uuid, item, tradeAmount, "成行売りの失敗による返却")
                        msg(p, "§c§l取引に失敗したためアイテムを返却しました。しばらくしてからやり直してください")
                        return@add
                    }
                }

                Man10Market.vault.deposit(p,tradeAmount * firstOrder.price)

                remainAmount -= tradeAmount

                msg(p, "§e§l${tradeAmount}個売却")
                msg(p, "§e電子マネーに${format(tradeAmount*firstOrder.price)}円追加されました")
                syncRecordLog(uuid, item, tradeAmount, firstOrder.price, "成行売り")
                syncLogTick(item, tradeAmount)
            }
        }
    }

    //指値
    fun sendOrderBuy(uuid: UUID, item: String, lot: Int, price: Double) {

        transactionQueue.add {

            val p = Bukkit.getOfflinePlayer(uuid)

            if (!isMarketItem(item)) {
                msg(p.player, "§c§l登録されていないアイテムです")
                return@add
            }

            if (lot <= 0) {
                msg(p.player, "§c§l注文数を1個以上にしてください")
                return@add
            }

            if (price < 1.0) {
                msg(p.player, "§c§l値段を1円以上にしてください")
                return@add
            }

            if (price!=price.toInt().toDouble()){
                msg(p.player, "§c§l少数以下の設定はできません")
                return@add
            }

            val nowPrice = getPrice(item)
            //売値より高い指値入れられない
            if (price >= nowPrice.ask) {
                msg(p.player, "§c§l売値(${format(nowPrice.ask)}円)より安い値段に設定してください")
                return@add
            }

            val fixedPrice = floor(price)

            val requireMoney = lot * fixedPrice

            if (!bankAPI.withdraw(uuid, requireMoney, "Man10MarketOrderBuy", "マーケット指値買い")) {
                msg(p.player, "§c§l銀行の残高が足りません！(必要金額:${format(requireMoney)})")
                return@add
            }

            val inserted = db.update(
                "INSERT INTO order_table (player, uuid, item_id, price, buy, sell, lot, entry_date) " +
                        "VALUES (?, ?, ?, ?, 1, 0, ?, DEFAULT)",
                p.name, uuid, item, fixedPrice, lot
            ).valueOrNull()

            //注文が入らなかったのに引き落としたままにしない
            if (inserted == null || inserted == 0) {
                bankAPI.deposit(uuid, requireMoney, "Man10MarketOrderBuy", "マーケット指値買いの発注失敗による返金")
                msg(p.player, "§c§l発注に失敗したため${format(requireMoney)}円を返金しました")
                return@add
            }

            if (fixedPrice > nowPrice.bid) {
                syncLogTick(item, 0)
            }

            msg(p.player, "§b§l指値買§e§lを発注しました")
            syncRecordLog(uuid, item, lot, price, "指値買い")
            syncLogTick(item, 0)

        }

    }

    fun sendOrderSell(uuid: UUID, item: String, lot: Int, price: Double) {

        transactionQueue.add {

            val p = Bukkit.getOfflinePlayer(uuid)

            if (!isMarketItem(item)) {
                msg(p.player, "§c§l登録されていないアイテムです")
                return@add
            }

            if (lot <= 0) {
                msg(p.player, "§c§l注文数を1個以上にしてください")
                return@add
            }

            if (price < 1.0) {
                msg(p.player, "§c§l値段を1円以上にしてください")
                return@add
            }

            if (price!=price.toInt().toDouble()){
                msg(p.player, "§c§l少数以下の設定はできません")
                return@add
            }

            val nowPrice = getPrice(item)

            //買値より安い指値を入れれない
            if (price <= nowPrice.bid) {
                msg(p.player, "§c§l買値(${format(nowPrice.bid)}円)より高い値段に設定してください")
                return@add
            }

            //相場の不正対策
            if (price > nowPrice.bid * 10 && nowPrice.bid != 0.0 && nowPrice.ask == 0.0) {
                msg(p.player, "§c§l売り注文がない状態で買値の10倍以上の価格は注文できません")
                return@add
            }

            val fixedPrice = floor(price)

            ItemBankAPI.takeItemAmount(uuid, uuid, item, lot) {
                if (it == null) {
                    msg(p.player, "§c§lアイテム取り出し失敗！")
                    return@takeItemAmount
                }

                val inserted = db.update(
                    "INSERT INTO order_table (player, uuid, item_id, price, buy, sell, lot, entry_date) " +
                            "VALUES (?, ?, ?, ?, 0, 1, ?, DEFAULT)",
                    p.name, uuid, item, fixedPrice, lot
                ).valueOrNull()

                //注文が入らなかったのにアイテムを取り上げたままにしない
                if (inserted == null || inserted == 0) {
                    depositItem(uuid, item, lot, "指値売りの発注失敗による返却")
                    msg(p.player, "§c§l発注に失敗したためアイテムを返却しました")
                    return@takeItemAmount
                }

                if (fixedPrice < nowPrice.ask) {
                    syncLogTick(item, 0)
                }

                msg(p.player, "§c§l指値売§e§lを発注しました")
                syncRecordLog(uuid, item, lot, price, "指値売り")
                syncLogTick(item, 0)

            }
        }

    }


    //指値の削除
    fun cancelOrder(uuid: UUID?, id: Int) {

        transactionQueue.add {

            val data = db.query("select * from order_table where id = ?", id) { rs ->
                if (rs.next()) readOrder(rs) else null
            }.valueOrNull() ?: return@add

            if (uuid != null && uuid != data.uuid)
                return@add

            //先に注文を消し、実際に消せた場合だけ返金・返却する。
            //返してから消すと、DELETEに失敗した時に注文を残したまま二重に返してしまう
            val deleted = db.update("DELETE from order_table where id = ?", id).valueOrNull()

            if (deleted == null) {
                msg(Bukkit.getPlayer(uuid ?: data.uuid), "§c§l注文のキャンセルに失敗しました。しばらくしてからやり直してください")
                return@add
            }

            //別経路で既に消えている(約定済みなど)
            if (deleted == 0) return@add

            //買い注文のキャンセル
            if (data.buy) {
                bankAPI.deposit(data.uuid, (data.lot * data.price), "CancelMarketOrderBuy", "マーケット指値買いキャンセル")
            }

            if (data.sell) {
                depositItem(data.uuid, data.item, data.lot, "指値売りのキャンセル")
            }

            //値段の変更があるかもしれないので呼ぶ
            syncLogTick(data.item, 0)
            syncRecordLog(data.uuid, data.item, data.lot, data.price, "指値取り消し")

        }


    }

    /**
     * 成りが入った時に指定個数指値を減らす。
     *
     * 読み込みと減算を同一トランザクションで行い、行ロックを取ってから更新する。
     * 旧実装はSELECT後にUPDATEを投げるだけで、書き込み失敗も戻り値に出ていなかった。
     */
    private fun syncTradeOrder(id: Int, amount: Int): TradeResult {

        val result = db.transaction("約定処理 orderID=$id") { con ->

            val data = con.executeQuery("select * from order_table where id = ? for update", id) { rs ->
                if (rs.next()) readOrder(rs) else null
            } ?: return@transaction null

            //他の約定と競合して数量が足りなくなった
            if (data.lot < amount) return@transaction null

            val newLot = data.lot - amount

            if (newLot == 0) {
                con.executeUpdate("DELETE from order_table where id = ?", id)
            } else {
                con.executeUpdate("UPDATE order_table SET lot = ? WHERE id = ?", newLot, id)
            }

            Pair(data, newLot)
        }

        //「DB障害」と「注文が無い」はどちらもnullになるので、結果の型で分ける
        val traded = when (result) {
            is DbResult.Failure -> return TradeResult.Error
            is DbResult.Success -> result.value
        } ?: return TradeResult.Unavailable

        val (data, newLot) = traded

        syncLogTick(data.item, amount)

        //指値買い
        if (data.buy) {
            depositItem(data.uuid, data.item, amount, "指値買いの約定")
        }

        //指値売り
        if (data.sell) {
            bankAPI.deposit(data.uuid, (amount * data.price), "Man10MarketOrderSell", "マーケット指値売り")
        }

        syncRecordLog(data.uuid, data.item, amount, data.price, "指値調整")

        return TradeResult.Traded(newLot)
    }

    /**
     * アイテムバンクへ入れる。入らなかった場合は復元できるよう情報を全て残す。
     */
    private fun depositItem(uuid: UUID, item: String, amount: Int, reason: String) {

        ItemBankAPI.addItemAmount(uuid, uuid, item, amount) {
            if (it == null) {
                instance.logger.severe(
                    "アイテムバンクへの追加に失敗しました($reason) uuid=$uuid item=$item amount=$amount"
                )
            }
        }
    }

    private sealed interface TradeResult {

        /** 約定した。残りの指値数量を持つ */
        data class Traded(val remainLot: Int) : TradeResult

        /** 注文が消えた・数量が足りない。やり直せる */
        data object Unavailable : TradeResult

        /** DB障害。やり直しても同じなので中断する */
        data object Error : TradeResult
    }

    /////////////////////////////////
    //注文処理を順番に捌いていくキュー
    //////////////////////////////////

    //      外部クラスからジョブを追加
    fun addJob(job:(db:Database)->Unit){
        transactionQueue.add(job)
    }

    fun runTransactionQueue() {

        //すでに起動していたら止める
        stopTransactionQueue()

        running = true
        transactionThread = Thread({ transaction() }, "Man10Market-Transaction")
        transactionThread.start()
    }

    /**
     * キューに残っているジョブを捌き切ってから停止する。
     * 途中で止めると、代金だけ引かれてアイテムが渡らないといった中途半端な状態が残る。
     */
    fun stopTransactionQueue() {

        if (!transactionThread.isAlive) return

        running = false
        transactionThread.join(SHUTDOWN_TIMEOUT_MS)

        if (transactionThread.isAlive) {
            instance.logger.warning(
                "取引スレッドが${SHUTDOWN_TIMEOUT_MS}ms以内に停止しなかったため中断します(未処理${transactionQueue.size}件)"
            )
            transactionThread.interrupt()
        }
    }

    private fun transaction() {

        while (true) {
            try {

                val action = transactionQueue.poll(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)

                if (action == null) {
                    //残りが無くなってから止める
                    if (!running) break
                    continue
                }

                action.invoke(db)

            } catch (e: InterruptedException) {
                Bukkit.getLogger().info("取引スレッドを停止しました")
                break
            } catch (e: Throwable) {
                instance.logger.log(Level.SEVERE, "取引処理でエラーが発生しました", e)
            }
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
        var date: Date

    )

    data class PriceData(
        var item: String,
        var ask: Double,
        var bid: Double,
        var price: Double = (ask + bid) / 2
    )

    class Lock {

        @Volatile
        private var isLock = false

        @Volatile
        private var hadLocked = false

        fun lock() {
            synchronized(this) {
                if (hadLocked) {
                    return
                }
                isLock = true
            }
            while (isLock) {
                Thread.sleep(1)
            }
        }

        fun unlock() {
            synchronized(this) {
                hadLocked = true
                isLock = false
            }
        }
    }

}
