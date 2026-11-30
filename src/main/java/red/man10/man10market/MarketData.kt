package red.man10.man10market

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import red.man10.man10itembank.ItemData
import red.man10.man10itembank.Man10ItemBank
import red.man10.man10itembank.service.ApiResult
import red.man10.man10itembank.service.SnapshotPriceResponse
import red.man10.man10itembank.service.SnapshotResponse
import red.man10.man10market.Man10Market.Companion.instance
import red.man10.man10market.Util.format
import red.man10.man10market.Util.prefix
import red.man10.man10market.map.PriceMap
import java.util.*
import java.util.concurrent.ConcurrentHashMap


///
///mce mibのデータを取得
///
object MarketData {

    /** 前回受け取った、銘柄ごとの価格と最高値・最安値。今回との差から通知を出す */
    private val lastPrices = ConcurrentHashMap<Int, SnapshotPriceResponse>()

    /** 価格マップを登録した時の、銘柄の一覧の版 */
    private var registeredItemsVersion: String? = null

    //onEnableでよぶ
    fun init(){
        ItemData.addSnapshotListener { onSnapshot(it) }
    }

    /**
     * 市場の状態が変わるたびに呼ばれる。
     *
     * 価格の変動はサービス側で起きるので、プラグインは前回受け取った値との差から、
     * 値上がり・値下がり・最高値更新・最安値更新の全体通知を出す。
     * 取得の間隔(1秒)の間に2回動いた場合は、1回の変動にまとまる。
     */
    private fun onSnapshot(snapshot: SnapshotResponse) {

        //銘柄が増減したら、価格マップを登録し直す
        if (snapshot.itemsVersion != registeredItemsVersion) {
            registeredItemsVersion = snapshot.itemsVersion
            Bukkit.getScheduler().runTask(instance, Runnable { PriceMap.registerPriceMap() })
        }

        snapshot.prices.orEmpty().forEach { price ->

            val item = ItemData.getItemData(price.itemId)?.itemKey ?: return@forEach

            //起動して最初に受け取った値は、比べる相手が無いので通知しない
            val last = lastPrices.put(price.itemId, price) ?: return@forEach

            tickEvent(item, last, price)
        }
    }

    private fun tickEvent(item: String, last: SnapshotPriceResponse, price: SnapshotPriceResponse) {

        if (price.ask != 0.0){

            if (price.price>last.price){
                Bukkit.broadcast(Component.text( "${prefix}§a${item}: ${format(last.price)}から${format(price.price)}へ値上がりしました"))
            }

            if (price.price<last.price){
                Bukkit.broadcast(Component.text( "${prefix}§c${item}: ${format(last.price)}から${format(price.price)}へ値下がりしました"))
            }

        }

        //高値更新
        //取引の履歴がまだ無い銘柄(最高値が0)に最初の買い指値が入っただけでは、更新として扱わない
        if (last.high > 0 && last.high < price.high) {
            Bukkit.broadcast(Component.text("${prefix}§a§lマーケット速報！！${item}:${format(price.high)}円 過去最高値更新！！！"))
        }

        //安値更新
        if (last.low > price.low) {
            Bukkit.broadcast(Component.text("${prefix}§c§lマーケット速報！！${item}:${format(price.low)}円 過去最安値更新！！！"))
        }
    }

    /**
     * ユーザーのアイテム資産の総額を見る。
     * 倉庫の在庫と、売りの指値に出している分を、現在の買値で評価した合計。nullは取得できなかった場合
     */
    fun getItemEstate(uuid: UUID, callback: (Double?) -> Unit) {

        Man10ItemBank.sender.execute {
            val result = Man10ItemBank.client.get("/api/Storage/$uuid/estate", EstateResponse::class.java)
            callback.invoke((result as? ApiResult.Success)?.value?.estate)
        }
    }

}
