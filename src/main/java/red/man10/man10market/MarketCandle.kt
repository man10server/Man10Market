package red.man10.man10market

import org.bukkit.Bukkit
import red.man10.man10market.util.mapRows
import red.man10.man10market.util.valueOrNull
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

object MarketCandle {


    private val hourlyCandleCache = ConcurrentHashMap<String,Pair<MarketData.MarketSeries,Date>>()
    private val dailyCandleCache = ConcurrentHashMap<String,Pair<MarketData.MarketSeries,Date>>()
    private val timer = Timer()

    fun schedule(){
        timer.schedule(
            object : TimerTask(){
                override fun run() {
                    Market.getItemIndex().forEach {
                        saveHour(it)
                        saveDay(it)
                        writeCSV(it,"hour")
                        writeCSV(it,"day")
                    }
                }
            },0,1000*60*5
        )

    }

    //一時間足のデータをDBに登録
    fun saveHour(item: String, volume: Int = 0){

        val nowPrice = Market.getPrice(item).bid
        val data = hourlyCandleCache[item]?: Pair(
            MarketData.MarketSeries(
                nowPrice,
                nowPrice,
                nowPrice,
                nowPrice
            ), Date()
        )
        val series = data.first

        val last = Calendar.getInstance()
        last.time = data.second

        val year = last.get(Calendar.YEAR)
        val month = last.get(Calendar.MONTH)+1
        val day = last.get(Calendar.DAY_OF_MONTH)
        val hour = last.get(Calendar.HOUR)

        val high = max(data.first.high,nowPrice)
        val low = min(data.first.low,nowPrice)

        series.high = high
        series.low = low

        Market.addJob { db ->

            val exists = db.query(
                "SELECT id from hour_table where item_id=? and year=? and month=? and day=? and hour=?",
                item, year, month, day, hour
            ) { rs -> rs.next() }.valueOrNull() ?: return@addJob

            // レコードが生成されていなかったら、新規で挿入
            if (!exists){
                db.update("INSERT INTO hour_table " +
                        "(item_id, open, high, low, close, year, month, day, hour, date, volume) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now(), ?)",
                    item, nowPrice, nowPrice, nowPrice, nowPrice, year, month, day, hour, volume)

                hourlyCandleCache.remove(item)
                return@addJob
            }

            //価格情報の更新
            val updated = db.update("UPDATE hour_table SET " +
                    "high=?,low=?,close=?,volume=volume+? where " +
                    "item_id=? and year=? and month=? and day=? and hour=?",
                high, low, nowPrice, volume, item, year, month, day, hour).valueOrNull() ?: return@addJob

            //書き込めなかった場合はキャッシュを進めず、次回に同じ足を作り直させる
            if (updated == 0) return@addJob

            hourlyCandleCache[item] = Pair(series,data.second)
        }
    }

    //日足のデータをDBに登録
    fun saveDay(item: String, volume: Int = 0){

        val nowPrice = Market.getPrice(item).bid
        val data = dailyCandleCache[item]?: Pair(
            MarketData.MarketSeries(
                nowPrice,
                nowPrice,
                nowPrice,
                nowPrice
            ), Date()
        )
        val series = data.first

        val last = Calendar.getInstance()
        last.time = data.second

        val year = last.get(Calendar.YEAR)
        val month = last.get(Calendar.MONTH)+1
        val day = last.get(Calendar.DAY_OF_MONTH)

        val high = max(data.first.high,nowPrice)
        val low = min(data.first.low,nowPrice)

        series.high = high
        series.low = low

        Market.addJob { db ->

            val exists = db.query(
                "SELECT id from day_table where item_id=? and year=? and month=? and day=?",
                item, year, month, day
            ) { rs -> rs.next() }.valueOrNull() ?: return@addJob

            // レコードが生成されていなかったら、新規で挿入
            if (!exists){
                db.update("INSERT INTO day_table " +
                        "(item_id, open, high, low, close, year, month,day, date, volume) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), ?)",
                    item, nowPrice, nowPrice, nowPrice, nowPrice, year, month, day, volume)

                dailyCandleCache.remove(item)
                return@addJob
            }

            //価格情報の更新
            val updated = db.update("UPDATE day_table SET " +
                    "high=?,low=?,close=?,volume=volume+? where " +
                    "item_id=? and year=? and month=? and day=?",
                high, low, nowPrice, volume, item, year, month, day).valueOrNull() ?: return@addJob

            //書き込めなかった場合はキャッシュを進めず、次回に同じ足を作り直させる
            if (updated == 0) return@addJob

            dailyCandleCache[item] = Pair(series,data.second)
        }
    }

    private fun writeCSV(item:String, tf:String){

        Market.addJob { db ->

            val id = Market.getItemNumber(item)

            //テーブル名はプレースホルダにできないため、受け付ける値を限定しておく
            val table = when (tf) {
                "hour" -> "hour_table"
                "day" -> "day_table"
                else -> return@addJob
            }

            val rows = db.query(
                "SELECT date,open,high,low,close,volume from $table where item_id=? order by date desc LIMIT 100",
                item
            ) { rs ->
                rs.mapRows {
                    "${SimpleDateFormat("yyyy-MM-dd HH:00:00").format(it.getTimestamp("date"))}," +
                            "${it.getDouble("open")},${it.getDouble("high")}," +
                            "${it.getDouble("low")},${it.getDouble("close")},${it.getInt("volume")}\n"
                }
            }.valueOrNull() ?: return@addJob

            try {

                val folder = File(Man10Market.instance.dataFolder.path+"/"+tf)
                if (!folder.exists()){
                    folder.mkdir()
                }

                val csv = File(Man10Market.instance.dataFolder.path+"/$tf/$id.csv")

                FileWriter(csv).use { writer ->
                    writer.write("date,open,high,low,close,volume\n")
                    rows.reversed().forEach { writer.write(it) }
                }

            }catch (e:Exception){
                Bukkit.getLogger().warning(e.message)
            }
        }
    }
}